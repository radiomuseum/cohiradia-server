# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Cohiradia serves archived SDR (software-defined radio) recordings for the Radiomuseum. It hosts large WAV/DAT IQ recording files, exposes metadata about them, and provides tooling to validate, transform, and repair the recording files and their metadata. It is a Quarkus 3.40 LTS (Java 25) multi-module Maven project. The server runs as a Docker image on the JVM; there are no native images.

## Modules

- **cohiradia-meta** — Domain library, no web framework. Owns the file/metadata model and all binary parsing:
  - `yaml/MetaData` — curated recording metadata (frequency, band, encoding, radio stations), read/written as YAML/JSON via `YamlRepository`.
  - `descriptor/RecordingDescriptor` + `RecordingPartDescriptor` — describes an on-disk recording split into parts; read from a `descriptor.yaml` in each recording directory (`DescriptorRepositoryImpl`).
  - `sdruno/` — parsers for SDRuno WAV header chunks (`RiffHeader`, `FmtHeader`, `DataHeader`, `AuxiHeader`, aggregated by `SdrUnoHeaders`) and a `Validator` that cross-checks header values against file size and YAML metadata. Parsing validates the chunk tags and fixed chunk sizes up front (`ChunkTag`) so non-SDRuno wav layouts (SDR Console `rcvr` chunk, extended fmt, ...) fail with a clear message instead of yielding garbage values.
  - `zip/VirtualZip` — deterministic store-only ZIP of a recording whose byte layout is precomputed from indexed part checksums (`crc32`/`sha256`/`mtime-epoch-ms`/`file-size-bytes` on `RecordingPartDescriptor`); serves arbitrary byte ranges without materializing the archive. Spec: `plans/spezifikation-download-system_1.md`.
  - `wav/`, `dat/` — filename conventions (`WavFilename`, `DatFilename`) and serialization helpers.
  - `utils/` — byte-level helpers (`ByteUtils`, `ByteArrayBuilder`) and `JacksonFactory` (shared YAML/JSON mappers).
  - `lts/` — long-term storage abstraction (`Storage`/`Bucket`); `StorageImpl` is currently a stub.
- **cohiradia-server** — Quarkus REST app that serves recordings and metadata. Depends on cohiradia-meta.
- **cohiradia-cli** — Picocli command-line tool for batch metadata/file operations. Depends on cohiradia-meta. Builds a single uber-jar (`target/*-runner.jar`), needs Java 25 where it runs.

Dependency direction: `server` and `cli` both depend on `meta`; `meta` depends on nothing internal.

## Server architecture

- `MetadataCache` (`@ApplicationScoped`, `@Startup`) — loads all `MetaData` (by id) and `RecordingDescriptor` (by id and by path) into in-memory `ConcurrentHashMap`s at boot. This is the central lookup used by every resource. Call `reload()` after files change on disk.
- Resources are grouped by feature package: `resources/metadata/` (`MetaDataResource` + DTOs, public read-only), `resources/stats/` (`StatsResource` + DTOs), `resources/files/` (downloads, see below), `resources/admin/` (operational endpoints).
- `HealthResource` (`/api/health`) — 200/503 for Docker (`compose.yaml`) and external monitoring: auth database readable, recordings reachable.
- `MetaDataResource` (`/api/metadata`) — public read-only JSON API (list, single item, attachments, info counts).
- **Access control** (`auth/`): `AccessPolicy` is the single, global path→role table and covers JAX-RS and static files. Unknown paths require `admin`, so every new endpoint must be listed there. Public: `/api/health`, `/api/userinfo`, `/api/metadata` read-only (the static site www.cohiradia.org fetches it from the browser, never close it), login/access forms, `app.css`. `user`: `/files`, `/view/recordings`. `admin`: everything else. State-changing cookie requests need an `Origin` equal to `rmorg.public.base-url`.
  - Packages, dependencies only point to the right: `security` (enforcement and who is signed in: `AccessPolicy`, `AuthMechanism`, `UserInfoResource`, `Viewer`) and one package per feature (`magiclink`, `accessrequest`) → `session` (cookie, sign-in methods, signatures) → `shared` (one-time tokens, rate limit, mails, page delivery) → `store` (`AuthRepository` and its records). A new sign-in method gets its own package next to `magiclink`.
  - `AuthMechanism` identifies the caller by `X-Admin-Token` (scripts, only `/api/admin`, `rmorg.admin.token`, empty = fail-closed), signed download link, or session cookie. Blocking a user takes effect immediately for sessions and links. Browsers get a redirect to `/view/login`, other clients 401.
  - `SignatureService`: HMAC for cookies and download links. `resources/files/SignedLinkFilter` redirects signed-in users to `/files/...?part=&u=&exp=&sig=`; metalinks contain signed URLs.
  - **Sign-in methods** all end in `SessionService.signIn(user, method, next, remember)`, the only place that issues the cookie. The cookie names the `SignInMethod`, which determines the session lifetime. To add one (OIDC, Radiomuseum login): new enum constant, own resource/service that establishes the `User`, public paths in `AccessPolicy`. Nothing behind the cookie may depend on the method.
  - `MagicLinkResource`/`MagicLinkService` (`/view/login`): the only method so far. `AccessResource`/`AccessService` (`/view/access`): access requests (form → confirm e-mail → admin decision), independent of the sign-in method. Mail links open a page with a button; only its POST redeems the one-time token (mail scanners). Responses must never reveal whether an address is known. Page and mail texts never live in Java, see i18n.
  - `AuthRepository`: SQLite file (`rmorg.auth.db`) with users, requests and token hashes; users are mirrored in memory because they are read on the event loop. New columns need a migration in `init()` (see `addLastSignIn`). Rejected requests are purged after 90 days, unconfirmed ones after 7.
  - **Static site** www.cohiradia.org (Hugo, separate repo): links to `/view/login?next=<its page>&lang=`, reads `/api/userinfo` (`UserInfoResource`, name and roles, UI only, never a security check) with `credentials: "include"` and posts to `/view/logout`. Its origin (`rmorg.site.base-url`) is trusted for exactly these; login and access forms stay here. Works only while both share the domain cohiradia.org.
- **i18n** (`i18n/`): all pages and mails exist in German and English. Page texts and mail subjects: type-safe bundle `Messages` with `resources/messages/msg_en.properties` + `msg_de.properties` (every key in both), `{msg:key}` in templates; scripts read them from the `data-*` attributes of `#texts`. Mail bodies: both languages in `templates/AuthMails/*.txt`. `RequestLanguage` picks `?lang=` → cookie → Accept-Language → English; render pages with `language.render(...)`. Users and access requests store their language for mails sent later. German texts: Swiss spelling (ss), formal "Sie".
- `AdminResource` and `UserAdminResource` (`/api/admin`) hold ALL mutating/operational endpoints except the public login/access forms: `/pull` (git pull metadata repo), `/reload` (rebuild cache), `/import` (async transform of all recordings, single-flight), `/import/{id}` (delete + re-transform one recording — destructive), `/index-checksums` (async `ChecksumIndexService`, prerequisite for `/files/zip`; GET for status), `/wav/nfn/{name}` (PATCH, surgically clears a wav's next-filename header field), `/users`, `/access-requests`. Never add mutating endpoints outside `/api/admin`.
- Download endpoints (`resources/files/`, one resource class per endpoint family, shared plumbing in `BaseFileResource`): `WavFileResource` `/files/wav` (single part, Range/resume), `DatFileResource` `/files/dat` (concatenated parts, Range/resume), `ZipFileResource` `/files/wavzip` (legacy on-the-fly zip, NOT resumable, kept unchanged) + `/files/zip` (resumable virtual zip via `VirtualZip`, strong ETag + Range/If-Range; 404 until the recording's checksums are indexed), `MetalinkResource` `/files/metalink` (RFC 5854 `.meta4` via `services/MetalinkService`; absolute URLs from `rmorg.public.base-url`), `TorrentResource` `/files/torrent` (pregenerated BitTorrent metainfo with BEP-19 web seed — the server is the initial seed; 404 until the indexer ran) + `/files/ws/{id}/{name}/{file}` (web-seed byte source, Range-capable). `AttachmentResource` `/files/attachment/{id}/{name}` (additional files from `attachments/` next to the parts; listed publicly by `/api/metadata/{id}/attachments`, delivered to signed-in users only). Range parsing lives in `resources/files/ByteRange`. `Dat2SDRUno` computes part checksums for free while transforming; the async indexer is `services/ChecksumIndexService` (also (re)generates `recording.torrent` next to each descriptor — torrent generation lives in `meta/torrent/TorrentFile`, optional tracker via `rmorg.torrent.announce`). Torrents are **disabled** unless `rmorg.torrent.enabled=true`: they would hand recordings to anonymous peers, and the web seed is not reachable for torrent clients without a session.
- `GitRepository` — wraps JGit to pull the metadata git repository (the parent dir of `rmorg.meta.base`).
- `TransformerFacade` — dispatches on the metadata `uri` extension: `.wav` → `SDRUno2SDRUno`, `.dat` → `Dat2SDRUno`.
- `ViewResource` (`/view/recordings`) — Qute-templated HTML views. Templates use type-safe `@CheckedTemplate` and live in `src/main/resources/templates/ViewResource/`. The detail pages of www.cohiradia.org link to `/view/recordings/{id}`, keep that path.
- Large binary files are streamed by the JAX-RS resources in `resources/files/` via `StreamingOutput`; they resolve files via `MetadataCache` + descriptor `basePath`.

### Required configuration

The server reads these config properties (see `ApplicationConfiguration`); they must point at real directories or startup fails:
- `rmorg.meta.base` — directory of YAML metadata files (its parent is the git repo pulled by `GitRepository`).
- `rmorg.descriptor.base` — directory whose subdirectories each contain a `descriptor.yaml` plus recording parts.
- `rmorg.storage.base` — long-term storage path (default `./cohistore`).

Access control needs in production:
- `rmorg.auth.initial-admin` — e-mail that becomes admin while no active admin exists.
- `rmorg.auth.db` — SQLite file (default `./cohiradia-auth.db`), include it in the backup.
- `quarkus.mailer.from`, `.host`, `.port`, `.username`, `.password`, `.start-tls` — without working SMTP nobody can sign in. Dev and test mode only log the mails.
- `rmorg.public.base-url` — must be the URL users see (default `https://archive.cohiradia.org`), otherwise forms are rejected and mail links are wrong.
- The proxy must not add its own `Access-Control-Allow-Origin` to `/api/userinfo`.
- Optional: `rmorg.site.base-url` (static site, `https://www.cohiradia.org`), `rmorg.auth.secret` (default: generated and kept in the database; changing it ends all sessions and links), `rmorg.auth.session-lifetime` (`PT12H`, cookie ends with the browser), `rmorg.auth.remembered-session-lifetime` (`P30D`, checkbox on the magic-link page), `rmorg.auth.download-link-lifetime` (`PT24H`), `quarkus.http.proxy.trusted-proxies` (when nginx is not on localhost).

## CLI

Entry point `Main` (`@QuarkusMain`) wires Picocli subcommands under the `cohiradia-cli` parent command, using `RunAll` execution. Subcommands (Picocli `name=`):
`sdruno-cleanup-filenames`, `sdruno-delete-next-filename`, `sdruno-repair-headers` (checks/fixes RIFF & data sizes against the file size; `--dry-run`, `--recursive`, preserves file timestamps), `sdruno-repair-times` (reconstructs corrupt auxi start/stop times from the filename timestamp + payload duration; same flags/timestamp behavior), `sdruno-verify-series` (read-only: per-directory chain integrity — next-filename references resolved across all wavs of the directory (chained parts need not share a filename prefix), one head per chain, no dangling refs/cycles/orphans; a series (same prefix + kHz suffix) split into several chains is judged by auxi times: seamless continuation = broken recording (issue), real gaps = separate recordings (info only) — plus filename-timestamp vs. header start time, skippable via `--skip-timestamp-check`; `--recursive`), `sdruno-split` (splits one large wav into chained parts ≤ `--max-size-mb`, default 2 GiB: per-part headers with proportional auxi times + next-filename chain, fast `FileChannel.transferTo` copy, collision-safe, `--dry-run`; source is kept and must be removed afterwards), `wav-to-sdruno` (alias `rf64-to-sdruno`; converts a foreign IQ wav — RF64 e.g. SDRconnect > 4 GB, or plain RIFF with a foreign chunk set e.g. SDR Console's `rcvr` chunk — into chained SDRuno parts ≤ `--max-size-mb`, default 2 GiB, with full 216-byte SDRuno headers; parsed read-only via the chunk-scanning `ForeignWavHeaders` (tolerates extended fmt, skips unknown chunks; `view` falls back to it for non-SDRuno files); start time and center frequency come from `--start`/`--center-freq-hz`, else the source auxi chunk, else the filename (`yyyyMMdd_HHmmss` UTC + `<n>Hz`/`<n>kHz`); zero/sentinel data sizes fall back to the file length; requires 16-bit stereo I/Q; rejects valid SDRuno files (use `sdruno-split`); single part gets no `_partN` suffix; same transferTo copy/collision/verify behavior as `sdruno-split`), `sdruno-update`, `view`, `validate`, `yaml-create`, `yaml-validate`, `yaml-uri-to-wav` (migrates metadata uris from .dat to the first wav part from the descriptor; surgical single-line edit, `--dry-run`), `yaml-excel-export`. Excel export uses Apache POI (`cli/template/`).

## Common commands

Use the Maven wrapper (`./mvnw`) from the repo root.

```bash
# Build everything (JVM), run tests
./mvnw clean install

# Build without tests
./mvnw clean install -DskipTests

# Run all tests: unit tests in cohiradia-meta, @QuarkusTest end-to-end tests in cohiradia-server
# (the server tests boot the app once against synthetic data from TestDataResource)
./mvnw test

# Run one module's tests
./mvnw -pl cohiradia-meta test
./mvnw -pl cohiradia-server -am test

# Run a single test class / method
./mvnw -pl cohiradia-meta test -Dtest=WavFilenameTest
./mvnw -pl cohiradia-server -am test -Dtest=FileEndpointsTest#wavMidRangeDeliversExactSlice

# Run the server in Quarkus dev mode (live reload)
./mvnw -pl cohiradia-server quarkus:dev

# Run the CLI in dev mode, passing args after --
./mvnw -pl cohiradia-cli quarkus:dev -Dquarkus.args="validate ..."

# Docker image of the server (runs all tests inside the build, needs no local JDK)
scripts/docker-build.sh

# Rebuild the committed Tailwind CSS after changing utility classes in Qute templates
# (downloads the standalone Tailwind CLI once into scripts/.tailwind/, no Node needed)
scripts/build-css.sh

# Smoke test against the packaged server (the JUnit e2e tests cover the same ground
# in-process; this script additionally verifies the real deployment artifact)
scripts/smoke-test.sh
```

Docker (server only): `Dockerfile` (multi-stage, fast-jar on Temurin 25), `compose.yaml` and `.env` (copy of `.env.example`, git-ignored, holds the whole configuration as environment variables: `rmorg.auth.initial-admin` → `RMORG_AUTH_INITIAL_ADMIN`). Descriptor and storage directories are mounted under the same path as on the host, because `descriptor.yaml` contains absolute `base-path`s. The port is only bound to 127.0.0.1 for the reverse proxy; the network has a fixed subnet so its gateway can be the trusted proxy. New required settings belong into `.env.example`.

## Conventions

- **Lombok** is used throughout (`@Data`, `@Builder`, `@Getter`, `@SneakyThrows`, `@Accessors(fluent = true)`). Note the mix of styles: meta domain classes (`RecordingDescriptor`) use **fluent accessors** (`descriptor.name()`), while `MetaData` uses standard bean getters (`getUri()`). Match the surrounding class.
- **CDI**: prefer `@Dependent`/`@ApplicationScoped` beans and field `@Inject` (the existing pattern), not constructor injection.
- **Jackson** YAML/JSON mappers must be obtained from `JacksonFactory` so JSR-310 date handling stays consistent. YAML keys are kebab-case via `@JsonProperty`.
- The `cohiradia-meta` `pom.xml` runs the Jandex plugin so its beans are indexed for Quarkus/Arc.
- **Styling** uses Tailwind v4: source of truth is `cohiradia-server/src/main/tailwind/app.css` (design tokens + legacy component classes); `scripts/build-css.sh` compiles it to the **committed** `META-INF/resources/view/css/app.css`, which `base.html` links. Look, colours and the menu in `base.html` follow www.cohiradia.org (Docsy/Bootstrap); update the menu here when it changes there. Primary actions and charts use `--brand` (green). Its URL carries a content hash (`Stylesheet`), because it is cached for a day. Never edit the compiled file; re-run the script after changing classes in templates and commit the output. Time-based stats bucketing is fixed to `Europe/Zurich` (`DownloadStatsRepository.ZONE`).
- **Forms**: public forms work without JavaScript and are validated on the server (`novalidate`, all errors at once, `field-error` linked by `aria-describedby`). `button[data-busy]` blocks double submits (script in `base.html`). Shared parts are Qute tags in `templates/tags/` (`steps`, `stateIcon`, `actor`). The page wrapper class is `page`, not `container` (clashes with a Tailwind utility).
- **Static assets must live under an already-proxied path prefix** (e.g. `/view/...`): the production reverse proxy (Plesk/nginx on archive.cohiradia.org) only forwards the known prefixes (`/view`, `/api`, `/files`, `/patch`) to Quarkus — a new top-level path returns a bare nginx 404 until the proxy config is extended.
- Packaging: server as Quarkus fast-jar (`target/quarkus-app/`), CLI as uber-jar.