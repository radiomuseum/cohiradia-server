# CLAUDE.md

Cohiradia serves archived SDR (software-defined radio) recordings of the Radiomuseum: large IQ wav files, their metadata, and tools to validate, convert and repair both. Quarkus 3.40 LTS, Java 25, Maven multi-module.

| Module | Content |
| --- | --- |
| `cohiradia-meta` | Domain library without web framework: metadata, descriptors, wav parsing. Depends on no other module |
| `cohiradia-server` | REST API, downloads, web pages, sign-in. Runs as Docker image on the JVM, no native image |
| `cohiradia-cli` | Picocli tool for batch work on files and metadata, one uber-jar |

Related repositories: `cohiradia-website` (Hugo, www.cohiradia.org) and `cohiradia-metadata` (the YAML files). Production is https://archive.cohiradia.org; cohiradia.radiomuseum.org only serves static files.

## Commands

```bash
./mvnw clean install                          # build everything with tests (-DskipTests without)
./mvnw -pl cohiradia-meta test                # one module
./mvnw -pl cohiradia-server -am test -Dtest=FileEndpointsTest#wavMidRangeDeliversExactSlice
./mvnw -pl cohiradia-server quarkus:dev       # needs the required settings below
./mvnw -pl cohiradia-cli quarkus:dev -Dquarkus.args="validate ..."
scripts/build-css.sh                          # after changing app.css or utility classes in templates
scripts/smoke-test.sh                         # against the packaged server, after ./mvnw package
scripts/docker-build.sh                       # image including all tests, needs no JDK
```

The server tests boot the app once against synthetic data from `TestDataResource`. The CLI has no tests.

## Data model (`cohiradia-meta`)

- `yaml/MetaData`: curated metadata of a recording. `descriptor/RecordingDescriptor`: the files on disk, read from the `descriptor.yaml` of each recording directory. It holds an **absolute** `base-path`, so Docker mounts these directories under the same path as on the host.
- `sdruno/`: parsers for SDRuno wav headers. They reject other layouts with a clear message instead of returning garbage; `ForeignWavHeaders` reads those (RF64, SDR Console). `Validator` checks headers against file size and metadata.
- `zip/VirtualZip`: store-only zip whose layout follows from the part checksums, so any byte range can be served without building the archive. Spec: `plans/spezifikation-download-system_1.md`.
- `lts/`: storage abstraction, `StorageImpl` is a stub.

## Server

- `MetadataCache` holds all metadata and descriptors in memory and is the lookup for every resource. Call `reload()` after files change on disk.
- Code is grouped by feature: `resources/{metadata,files,stats,admin}`, `view` (HTML pages), `auth`, `i18n`. HTML is Qute with `@CheckedTemplate`.
- **All mutating endpoints live under `/api/admin`**, except the sign-in, sign-out and access request forms.
- Operations with consequences: `/api/admin/import` converts all recordings, `/import/{id}` **deletes and converts again**, `/index-checksums` is the prerequisite for `/files/zip`. `TransformerFacade` picks the converter by the `uri` extension.
- `/api/health` returns 503 when the auth database or the recordings are unreachable. Used by `compose.yaml` and external monitoring.

### Downloads (`resources/files/`)

One class per endpoint, shared code in `BaseFileResource` and `ByteRange`. All recording downloads are resumable except `/files/wavzip`, a legacy endpoint that stays unchanged.

- `/files/zip`: 404 until the checksums are indexed (`ChecksumIndexService`, also creates the torrents).
- `/files/attachment/{id}/{name}`: files from `attachments/` next to the parts. Names are public through `/api/metadata/{id}/attachments`, the files need a sign-in.
- Torrents stay disabled (`rmorg.torrent.enabled`): they would hand recordings to anonymous peers.
- `SignedLinkFilter` redirects signed-in users from wav, dat and zip URLs to signed, time-limited ones that also work in a download manager. Metalinks contain such URLs.

### Access control (`auth/`)

- `AccessPolicy` is the single path→role table for endpoints and static files. **Unlisted paths require `admin`**, so add every new public or user path there. State-changing cookie requests need an `Origin` equal to `rmorg.public.base-url`.
- Roles: `user` reads `/files` and `/view/recordings`, `admin` may do everything. Public are the metadata API, health, userinfo, the stylesheet and the sign-in and request forms.
- `AuthMechanism` accepts a session cookie, a signed download link, or `X-Admin-Token` (scripts, only `/api/admin`, disabled while `rmorg.admin.token` is empty). Blocking a user takes effect at once.
- Package dependencies only point to the right: `security`, `magiclink`, `accessrequest` → `session` → `shared` → `store`.
- Every sign-in method ends in `SessionService.signIn`, the only place that issues the cookie. A new one needs a `SignInMethod` constant, its own package next to `magiclink`, and its public paths in `AccessPolicy`. Nothing behind the cookie may depend on the method.
- **Responses must never reveal whether an address is known.** Links in mails open a page whose button redeems the one-time token, because mail scanners follow links.
- `store` holds one repository per topic on top of `AuthDatabase` (SQLite, schema, transactions). Changes across repositories go through `AuthDatabase.inTransaction`, see `AccessService`. `UserRepository` mirrors users in memory, because they are read on the event loop. New columns need a migration in `AuthDatabase.init()`, see `addLastSignIn`.

### Contract with other repositories

- `cohiradia-website` reads `/api/metadata` and `/api/userinfo` from the browser, links to `/view/recordings/{id}` and `/view/login?next=&lang=`, and posts to `/view/logout`. Keep these paths. `userinfo` only controls what the site shows, it is no security check. This works only while both hosts share the domain cohiradia.org.
- `cohiradia-metadata` calls `/api/admin/pull` and `/reload` from its GitHub workflow after each push. It validates with the CLI jar published on cohiradia.radiomuseum.org, on Java 25; raise its version together with ours.

### Configuration

- `.env.example` lists all production settings as environment variables (`rmorg.auth.db` → `RMORG_AUTH_DB`). New required settings belong there; defaults are in `ApplicationConfiguration`.
- Required to start: `rmorg.meta.base` (YAML files, its parent is the git repository that `pull` updates) and `rmorg.descriptor.base`.
- Nobody can sign in without working SMTP (`quarkus.mailer.*`). Dev and test mode only log mails.
- `rmorg.auth.initial-admin` becomes admin while no active admin exists. Changing `rmorg.auth.secret` ends all sessions and links.
- The reverse proxy only forwards `/view`, `/api` and `/files`. **New pages and static files must live below one of them.** It must not add its own `Access-Control-Allow-Origin` to `/api/userinfo`.
- `quarkus.http.proxy.trusted-proxies` must contain the proxy, otherwise all clients share one rate limit. `compose.yaml` uses a fixed subnet for that.

## CLI

`Main` registers the subcommands; `--help` describes each one. Commands that change recordings offer `--dry-run`, except `sdruno-update` and `sdruno-delete-next-filename`.

- `sdruno-split` divides large SDRuno files, `wav-to-sdruno` converts foreign ones (16-bit stereo only). Both write chained parts of at most 2 GiB, never overwrite, and keep the source.
- `sdruno-verify-series` only reads. A series in several chains is an error if the times continue seamlessly; real gaps mean separate recordings.
- The repair commands preserve the timestamps of the files.

## Conventions

- **Methods**: one level of abstraction. A method reads as a list of named steps, the details go into private methods below it. Conditions with more than two operands get a name (`isPublicRead`). No nested `?:`, no calls nested more than two deep. Example: `AuthMechanism.identify`.
- **Lombok**: `RecordingDescriptor` uses fluent accessors (`descriptor.name()`), `MetaData` bean getters (`getUri()`). Match the surrounding class.
- **CDI**: field `@Inject`, not constructor injection.
- **Jackson** mappers only from `JacksonFactory` (date handling). YAML keys are kebab-case via `@JsonProperty`.
- **Texts** never live in Java. Everything exists in German and English: page texts and mail subjects in `Messages` plus `msg_de.properties` and `msg_en.properties` (every key in both), mail bodies in `templates/AuthMails/`. German uses Swiss spelling (ss) and formal "Sie". Render pages with `language.render(...)`.
- **Styling**: Tailwind v4, source is `cohiradia-server/src/main/tailwind/app.css`. The compiled `view/css/app.css` is committed; never edit it. Look and menu follow www.cohiradia.org, so update the menu in `base.html` when it changes there. The page wrapper class is `page`, because `container` clashes with Tailwind.
- **Forms**: public forms work without JavaScript, are validated on the server and show all errors at once next to the fields. `button[data-busy]` prevents double submits. Shared parts are Qute tags in `templates/tags/`.
- **Qute**: `{` directly followed by a letter starts an expression, so put a space or line break after it in inline scripts.
- **Statistics** use the time zone `Europe/Zurich` (`DownloadStatsRepository.ZONE`).
