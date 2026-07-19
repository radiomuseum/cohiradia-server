# Spezifikation: Download-System für große Projektdateien

**Virtuelles Store-only-ZIP mit HTTP-Range-Support (Java-Backend)**

| | |
|---|---|
| Version | 1.0 |
| Datum | 2026-07-19 |
| Status | Zur Umsetzung freigegeben |
| Zielplattform | Java 17+, bestehendes Java-Backend (Framework-neutral, Hinweise für Spring Boot) |

---

## 1. Ziel und Scope

### 1.1 Ziel

Externe, technisch nicht versierte Nutzer laden per Browser aus einem ca. 2 TB großen Datenbestand:

1. **Einzeldateien** (~2 GB) — resumierbar über HTTP Range Requests.
2. **Komplette Projekte** (15–50 GB) — als **ein** ZIP-Download, ebenfalls resumierbar, **ohne dass das ZIP jemals auf Platte oder im RAM materialisiert wird**.

Kernmechanismus: Ein Store-only-ZIP (Kompressionsmethode 0) hat ein vollständig vorausberechenbares Byte-Layout. Der Server beantwortet jeden Range-Request auf das *virtuelle* ZIP, indem er Header-Bytes on-the-fly generiert und Datei-Inhalte direkt aus den Quelldateien liest.

### 1.2 Nicht-Ziele (V1)

* Keine Kompression (Daten sind hochentropisch).
* Keine Authentifizierung/Autorisierung (Links genügen; Architektur darf spätere Auth nicht verbauen).
* Kein Multi-Range-Support (`Range: bytes=0-5,10-20` → Antwort 200, siehe §7.4).
* Keine Einzeldateien ≥ 4 GiB (Validierung im Indexer, siehe §5.2; Randbedingung: Dateien sind ~2 GB).
* Kein Metalink/BITS/Torrent (optional V2, siehe §12).
* Keine ZIP-Verschlüsselung, keine Kommentare, keine leeren Verzeichniseinträge.

### 1.3 Verbindlichkeitsgrade

MUSS / DARF NICHT / SOLL / KANN im Sinne von RFC 2119.

---

## 2. Begriffe

| Begriff | Bedeutung |
|---|---|
| **Projekt** | Ein Verzeichnis im Storage mit n Dateien (`chunkXX.dat`), 15–50 GB gesamt. |
| **Manifest** | Pro Projekt erzeugte Metadaten-Datei (JSON): Dateiliste, Größen, CRC-32, SHA-256, Zeitstempel. Single Source of Truth für das ZIP-Layout. |
| **Virtuelles ZIP** | Das deterministische Store-only-ZIP eines Projekts, definiert ausschließlich durch das Manifest. Es existiert nie als Datei. |
| **Layout-Tabelle** | Geordnete Liste von Segmenten (generierte Bytes bzw. Dateiabschnitte) mit absoluten Byte-Offsets im virtuellen ZIP. |
| **Segment** | Zusammenhängender Byte-Bereich des virtuellen ZIP aus genau einer Quelle: `GENERATED` (vom Server erzeugte Header-/Directory-Bytes) oder `FILE` (Inhalt einer Quelldatei). |
| **LFH / CDH / EOCD** | Local File Header / Central Directory Header / End of Central Directory Record (ZIP-Format, PKWARE APPNOTE 6.3.x). |

---

## 3. Systemübersicht

```
                        ┌─────────────────────────────────────────┐
                        │              Java-Backend               │
 Browser ── HTTPS ──►   │                                         │
 (nginx-Reverse-Proxy   │  ┌───────────┐   ┌──────────────────┐   │
  davor, §10)           │  │ HTTP-Layer │──►│  VirtualZip      │   │      ┌──────────┐
                        │  │ (§7)       │   │  Layout-Engine   │───┼─────►│ Storage  │
                        │  └───────────┘   │  (§5, §6)        │   │ read │ 2 TB     │
                        │        │         └──────────────────┘   │      │ Projekt_*/│
                        │        ▼                 ▲              │      └──────────┘
                        │  ┌───────────┐   ┌──────────────┐       │            ▲
                        │  │ Projekt-  │   │ ManifestStore │      │            │
                        │  │ Listen-API│◄──│ (§4.4)        │◄─────┼── liest ───┘
                        │  └───────────┘   └──────────────┘       │   Manifeste
                        └─────────────────────────────────────────┘
                                                  ▲
                                    ┌─────────────┴─────────────┐
                                    │  Indexer (CLI/Job, §9)    │
                                    │  einmalig + bei Änderung  │
                                    └───────────────────────────┘
```

Komponenten:

1. **Indexer** (§9): Offline-Job. Liest jede Datei einmal, berechnet CRC-32 und SHA-256, schreibt Manifest atomar.
2. **ManifestStore** (§4.4): Lädt Manifeste beim Start, hält sie im RAM, erkennt Aktualisierungen.
3. **VirtualZip-Layout-Engine** (§5, §6): Berechnet aus einem Manifest die Layout-Tabelle; liefert beliebige Byte-Bereiche des virtuellen ZIP.
4. **HTTP-Layer** (§7, §8): Endpoints, Range-/If-Range-/ETag-Semantik, Streaming.
5. **Frontend** (§11): Statische Downloadseite.

---

## 4. Manifest

### 4.1 Speicherort und Format

* Pro Projekt eine Datei `<manifestRoot>/<projectId>.manifest.json`, UTF-8, JSON.
* `projectId` = Verzeichnisname des Projekts im Storage. MUSS dem Muster `^[A-Za-z0-9._-]{1,128}$` entsprechen; andere Verzeichnisse werden vom Indexer abgelehnt (Log-Warnung).

### 4.2 Schema

```json
{
  "manifestFormatVersion": 1,
  "projectId": "Projekt_A",
  "displayName": "Projekt A",
  "projectTimestamp": "2026-07-01T12:00:00Z",
  "files": [
    {
      "name": "chunk01.dat",
      "size": 2147483648,
      "crc32": "9A3F2C10",
      "sha256": "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
      "mtimeEpochMs": 1751371200000
    }
  ],
  "sha256sumsEntry": {
    "size": 1234,
    "crc32": "0F1E2D3C"
  }
}
```

Feldregeln:

| Feld | Regel |
|---|---|
| `projectTimestamp` | ISO-8601 UTC. MUSS gesetzt werden auf die größte mtime aller Projektdateien zum Indexierungszeitpunkt (sekundengenau, abgerundet). Dient als fester ZIP-Zeitstempel (§5.4) und `Last-Modified`. |
| `files[]` | **Sortierung: aufsteigend nach `name`, byteweiser Vergleich der UTF-8-Codierung** (keine Locale, kein Case-Folding). Diese Reihenfolge ist die ZIP-Eintragsreihenfolge und MUSS stabil sein. |
| `files[].name` | Dateiname ohne Pfad. MUSS `^[A-Za-z0-9._-]{1,255}$` entsprechen; sonst Indexer-Fehler für das Projekt. |
| `files[].size` | Bytes. MUSS `> 0` und `< 4294967295` (0xFFFFFFFF) sein, sonst Indexer-Fehler (§1.2). |
| `files[].crc32` | CRC-32 (ISO-3309, Polynom 0xEDB88320 reflektiert — identisch `java.util.zip.CRC32`), 8 Hex-Zeichen, Großbuchstaben, führende Nullen. |
| `files[].sha256` | 64 Hex-Zeichen, Kleinbuchstaben. |
| `files[].mtimeEpochMs` | mtime zum Indexierungszeitpunkt; nur für Staleness-Prüfung (§7.7), geht NICHT ins ZIP-Layout ein. |
| `sha256sumsEntry` | Größe und CRC-32 des generierten `SHA256SUMS.txt`-Eintrags (§4.3), vom Indexer berechnet. |

Der Storage-Pfad einer Datei ergibt sich ausschließlich als `<storageRoot>/<projectId>/<name>` — er wird NICHT im Manifest gespeichert und NIEMALS aus Nutzereingaben gebildet (§13.1).

### 4.3 Generierter Eintrag `SHA256SUMS.txt`

Das virtuelle ZIP enthält als **ersten** Eintrag eine generierte Prüfsummendatei.

* ZIP-Pfad: `<projectId>/SHA256SUMS.txt`.
* Inhalt, byte-exakt definiert: für jede Datei aus `files[]` in Manifest-Reihenfolge eine Zeile im GNU-coreutils-Format:
  `<sha256 lowercase-hex>` + zwei Leerzeichen (0x20 0x20) + `<name>` + LF (0x0A). Keine BOM, kein abschließender Extra-Umbruch, UTF-8.
* Der Indexer berechnet `size` und `crc32` dieses Inhalts und legt sie als `sha256sumsEntry` ab. Die Engine MUSS den Inhalt zur Laufzeit deterministisch aus dem Manifest reproduzieren; ein Assertion-Check gegen `sha256sumsEntry.size`/`crc32` beim Laden des Manifests MUSS fehlschlagen, wenn die Reproduktion abweicht (dann Manifest ungültig, Projekt offline).

### 4.4 ManifestStore

* Lädt beim Start alle `*.manifest.json`, validiert (Schema, Sortierung, Regex, Größenlimits, `sha256sumsEntry`-Check) und baut pro Projekt einmalig die Layout-Tabelle (§6.1). Ungültige Manifeste: Projekt nicht anbieten, Fehler loggen, übrige Projekte normal bedienen.
* Aktualisierung: KANN per Datei-Watch oder Admin-Endpoint (`POST /admin/reload`, nur localhost) erfolgen. Ein neues Manifest ersetzt das alte atomar (Referenztausch); laufende Downloads auf dem alten Stand laufen mit der alten Layout-Tabelle weiter, neue Requests sehen den neuen ETag.

### 4.5 ETag (projektweit)

Der ETag des virtuellen ZIP ist ein **starker** Validator:

```
etagInput = projectId ‖ 0x0A ‖ projectTimestamp ‖ 0x0A
            ‖ für jede Datei in Manifest-Reihenfolge:
                name ‖ 0x0A ‖ decimal(size) ‖ 0x0A ‖ crc32hex ‖ 0x0A ‖ sha256hex ‖ 0x0A
etag = "\"z1-" + lowercase-hex(SHA-256(etagInput))[0..31] + "\""
```

(32 Hex-Zeichen genügen; Präfix `z1-` versioniert das ETag-Schema. Anführungszeichen gehören zum ETag-Wert.)

---

## 5. Virtuelles ZIP: Byte-Layout

### 5.1 Determinismus-Invarianten

Das ZIP MUSS byte-identisch reproduzierbar sein, solange sich das Manifest nicht ändert. Daher sind **alle** variablen Größen fixiert:

1. Eintragsreihenfolge = `SHA256SUMS.txt`, dann `files[]` in Manifest-Reihenfolge.
2. Zeitstempel aller Einträge = `projectTimestamp` (Umrechnung §5.4). Kein mtime der Quelldateien.
3. Keine Data Descriptors (General-Purpose-Flag Bit 3 = 0) — CRC und Größen stehen im LFH, da vorab bekannt.
4. Extra-Fields: exakt die in §5.5/§5.6 definierten, keine weiteren (insbesondere keine NTFS/Unix-Timestamps).
5. Kein Archiv-Kommentar, keine Datei-Kommentare.
6. Alle Mehrbyte-Zahlen Little-Endian (ZIP-Standard).

### 5.2 Größenregeln (ZIP64)

* Einzeldateien sind `< 0xFFFFFFFF` Bytes (vom Indexer erzwungen) → LFH und CDH tragen echte 32-Bit-Größen und echten CRC; **kein** ZIP64-Feld für Größen.
* Das Archiv gesamt kann und wird 4 GiB überschreiten → LFH-**Offsets** passen nicht in 32 Bit. Regel: **Jeder** CDH erhält immer ein ZIP64-Extra-Field, das nur den 8-Byte-LFH-Offset enthält; das 32-Bit-Offsetfeld im CDH ist immer `0xFFFFFFFF` (§5.6). „Immer" (statt „nur wenn nötig") hält alle CDH-Größen offsetunabhängig und die Layout-Rechnung trivial.
* Es werden immer geschrieben: ZIP64 EOCD Record, ZIP64 EOCD Locator, EOCD (§5.7–5.9).
* Anzahl Einträge: praktisch ≤ ~30; der Indexer MUSS bei > 65534 Einträgen ablehnen (dann wären weitere ZIP64-Felder nötig, V1 nicht unterstützt).

### 5.3 Gesamtstruktur

```
Offset 0
  LFH(SHA256SUMS.txt)  ‖ Inhalt SHA256SUMS.txt
  LFH(file 1)          ‖ Inhalt file 1
  ...
  LFH(file n)          ‖ Inhalt file n
  CDH(SHA256SUMS.txt) CDH(file 1) ... CDH(file n)     ← "Central Directory"
  ZIP64 EOCD Record (56 Bytes)
  ZIP64 EOCD Locator (20 Bytes)
  EOCD (22 Bytes)
Ende = totalSize
```

Für Eintrag *i* (0-basiert, Eintrag 0 = `SHA256SUMS.txt`) mit ZIP-Pfad `p_i` (UTF-8-Bytelänge `nameLen_i`) und Inhaltsgröße `size_i`:

```
lfhLen_i   = 30 + nameLen_i                       (kein Extra-Field im LFH)
cdhLen_i   = 46 + nameLen_i + 12                  (12 = ZIP64-Extra, §5.6)
lfhOffset_0 = 0
lfhOffset_i = lfhOffset_{i-1} + lfhLen_{i-1} + size_{i-1}
cdOffset    = lfhOffset_n + lfhLen_n + size_n     (n = letzter Eintrag)
cdSize      = Σ cdhLen_i
zip64EocdOffset = cdOffset + cdSize
totalSize   = zip64EocdOffset + 56 + 20 + 22
```

ZIP-Pfade: `p_0 = projectId + "/SHA256SUMS.txt"`, `p_i = projectId + "/" + files[i-1].name`. Separator ist `/` (0x2F). Pfade sind reine ASCII-Teilmenge von UTF-8 (durch §4.2-Regex garantiert), Bit 11 wird dennoch gesetzt (§5.5).

### 5.4 DOS-Zeitstempel

`projectTimestamp` wird als UTC interpretiert und feldweise codiert (keine Zeitzonenumrechnung):

```
dosTime = (hour << 11) | (minute << 5) | (second / 2)       // 2-Sekunden-Auflösung, abgerundet
dosDate = ((year - 1980) << 9) | (month << 5) | day          // month 1–12, day 1–31
```

Liegt `projectTimestamp` vor 1980-01-01, MUSS `dosDate = 0x0021` (1980-01-01), `dosTime = 0` verwendet werden.

### 5.5 Local File Header (je Eintrag, 30 + nameLen Bytes)

| # | Feld | Größe | Wert |
|---|---|---|---|
| 1 | Signatur | 4 | `50 4B 03 04` (0x04034B50) |
| 2 | Version needed | 2 | `45` (= 4.5, ZIP64-Archiv) |
| 3 | General purpose flags | 2 | `0x0800` (nur Bit 11: UTF-8-Namen) |
| 4 | Compression method | 2 | `0` (store) |
| 5 | Mod time | 2 | `dosTime` (§5.4) |
| 6 | Mod date | 2 | `dosDate` (§5.4) |
| 7 | CRC-32 | 4 | aus Manifest |
| 8 | Compressed size | 4 | `size_i` |
| 9 | Uncompressed size | 4 | `size_i` |
| 10 | File name length | 2 | `nameLen_i` |
| 11 | Extra field length | 2 | `0` |
| 12 | File name | var | `p_i` (UTF-8) |

### 5.6 Central Directory Header (je Eintrag, 46 + nameLen + 12 Bytes)

| # | Feld | Größe | Wert |
|---|---|---|---|
| 1 | Signatur | 4 | `50 4B 01 02` (0x02014B50) |
| 2 | Version made by | 2 | `45` (Host-Byte 0 = MS-DOS/FAT) |
| 3 | Version needed | 2 | `45` |
| 4 | General purpose flags | 2 | `0x0800` |
| 5 | Compression method | 2 | `0` |
| 6 | Mod time / Mod date | 2+2 | wie LFH |
| 7 | CRC-32 | 4 | aus Manifest |
| 8 | Compressed / Uncompressed size | 4+4 | `size_i` / `size_i` |
| 9 | File name length | 2 | `nameLen_i` |
| 10 | Extra field length | 2 | `12` |
| 11 | File comment length | 2 | `0` |
| 12 | Disk number start | 2 | `0` |
| 13 | Internal attributes | 2 | `0` |
| 14 | External attributes | 4 | `0` |
| 15 | Relative LFH offset | 4 | `0xFFFFFFFF` (Sentinel → ZIP64-Extra) |
| 16 | File name | var | `p_i` |
| 17 | **ZIP64-Extra-Field** | 12 | Header-ID `0x0001` (2 B), Data-Size `8` (2 B), LFH-Offset `lfhOffset_i` (8 B) |

Das ZIP64-Extra enthält **nur** das Offset-Feld (Reihenfolge-Regel der APPNOTE: es erscheinen nur die Felder, deren 32-Bit-Pendant `0xFFFFFFFF` ist — hier ausschließlich der Offset).

### 5.7 ZIP64 End of Central Directory Record (56 Bytes)

| Feld | Größe | Wert |
|---|---|---|
| Signatur | 4 | `50 4B 06 06` (0x06064B50) |
| Size of record (ab Feld „Version made by") | 8 | `44` |
| Version made by / Version needed | 2+2 | `45` / `45` |
| Disk number / Disk with CD | 4+4 | `0` / `0` |
| Entries this disk / Entries total | 8+8 | `N` / `N` (N = Anzahl Einträge inkl. SHA256SUMS.txt) |
| CD size | 8 | `cdSize` |
| CD offset | 8 | `cdOffset` |

### 5.8 ZIP64 EOCD Locator (20 Bytes)

| Feld | Größe | Wert |
|---|---|---|
| Signatur | 4 | `50 4B 06 07` (0x07064B50) |
| Disk with ZIP64 EOCD | 4 | `0` |
| Offset ZIP64 EOCD | 8 | `zip64EocdOffset` |
| Total disks | 4 | `1` |

### 5.9 EOCD (22 Bytes)

| Feld | Größe | Wert |
|---|---|---|
| Signatur | 4 | `50 4B 05 06` (0x06054B50) |
| Disk number / Disk with CD | 2+2 | `0` / `0` |
| Entries this disk / total | 2+2 | `N` / `N` (N passt immer, da ≤ 65534 erzwungen) |
| CD size | 4 | `cdSize`, falls `< 0xFFFFFFFF`, sonst `0xFFFFFFFF` (praktisch immer echt: CD ist winzig) |
| CD offset | 4 | `cdOffset`, falls `< 0xFFFFFFFF`, sonst `0xFFFFFFFF` (bei > 4-GiB-Archiven immer Sentinel) |
| Comment length | 2 | `0` |

---

## 6. Layout-Engine (Java)

### 6.1 Layout-Tabelle

Beim Laden eines Manifests wird einmalig eine unveränderliche Segmentliste gebaut. Jedes Segment kennt seinen absoluten Start-Offset im virtuellen ZIP und seine Länge:

```
Segmente für Projekt mit Einträgen e_0..e_n:
  GENERATED  lfhBytes(e_0)                  @ lfhOffset_0
  GENERATED  contentBytes(SHA256SUMS.txt)   @ lfhOffset_0 + lfhLen_0   (Inhalt generiert, §4.3)
  GENERATED  lfhBytes(e_1)                  @ lfhOffset_1
  FILE       storageRoot/projectId/name_1   @ lfhOffset_1 + lfhLen_1, Länge size_1
  ...
  GENERATED  cd ‖ zip64Eocd ‖ zip64Locator ‖ eocd   @ cdOffset       (ein Segment, „Tail")
```

* `GENERATED`-Segmente SOLLEN als vorab gebaute `byte[]` im RAM liegen (pro Projekt insgesamt wenige KB: alle LFHs + SHA256SUMS-Inhalt + Tail). Damit ist die Streaming-Schleife trivial und garantiert deterministisch.
* `FILE`-Segmente referenzieren nur den Pfad und die erwartete Größe; Datei-Handles werden erst beim Streamen geöffnet.

### 6.2 Kern-API

```java
public final class VirtualZip {
    /** Baut Layout-Tabelle; validiert sha256sumsEntry (§4.3). */
    public static VirtualZip of(ProjectManifest manifest, Path storageRoot);

    public long totalSize();
    public String etag();          // §4.5
    public Instant lastModified(); // = projectTimestamp

    /**
     * Schreibt die Bytes [from, toInclusive] des virtuellen ZIP nach out.
     * from/to sind vorvalidiert: 0 <= from <= toInclusive < totalSize().
     * Wirft StaleSourceException bei Größen-/mtime-Abweichung einer Quelldatei (§7.7).
     */
    public void write(long from, long toInclusive, OutputStream out) throws IOException;
}
```

### 6.3 Range-Auflösung (normativer Algorithmus)

```
write(from, to, out):
  idx = binarySearch(segments, from)          // Segment, das 'from' enthält
                                              // (Segmente nach startOffset sortiert)
  pos = from
  while pos <= to:
    seg      = segments[idx]
    segStart = pos - seg.startOffset          // Offset innerhalb des Segments
    segLen   = min(seg.length - segStart, to - pos + 1)
    if seg is GENERATED:
        out.write(seg.bytes, (int) segStart, (int) segLen)
    else: // FILE
        checkFreshness(seg)                   // §7.7: Files.size == erwartete Größe,
                                              // mtime == manifest.mtimeEpochMs; sonst StaleSourceException
        try (FileChannel ch = FileChannel.open(seg.path, READ)):
            transferFully(ch, segStart, segLen, out)   // transferTo-Schleife, §6.4
    pos += segLen
    idx += 1
```

### 6.4 Streaming-Anforderungen

* `transferFully` MUSS `FileChannel.transferTo` in einer Schleife verwenden (transferTo darf weniger Bytes übertragen als angefordert) mit Ziel `Channels.newChannel(out)`. Fallback bei nicht unterstütztem Kanal: Kopierpuffer ≥ 256 KiB, direkt alloziert, wiederverwendet.
* Heap-Verbrauch pro laufendem Download MUSS unabhängig von Download- und Range-Größe sein (Zielwert: < 1 MiB zzgl. der projektweiten GENERATED-Bytes).
* `write` MUSS `IOException` des Ausgabestroms (Client-Abbruch) unverändert propagieren; der Aufrufer behandelt sie als normalen Abbruch (Log-Level DEBUG, kein Error).

---

## 7. HTTP-Spezifikation: Projekt-Download

### 7.1 Endpoint

```
GET|HEAD /download/{projectId}.zip
```

`projectId` wird ausschließlich als Schlüssel im ManifestStore aufgelöst. Unbekannt/ungültig → `404`. Es findet keinerlei Dateisystem-Auflösung aus dem Request-Pfad statt.

### 7.2 Antwort-Header (immer, bei 200 und 206)

| Header | Wert |
|---|---|
| `Content-Type` | `application/zip` |
| `Content-Disposition` | `attachment; filename="<projectId>.zip"` (projectId ist per Regex ASCII-sicher) |
| `Accept-Ranges` | `bytes` |
| `ETag` | §4.5 (starker Validator) |
| `Last-Modified` | `projectTimestamp` (RFC 7231 HTTP-date) |
| `Cache-Control` | `no-transform` |
| `X-Content-Type-Options` | `nosniff` |

`Content-Encoding` DARF NICHT gesetzt werden; jede Kompressions-/Transformationsschicht (Servlet-Filter, Framework-Auto-Gzip) MUSS für `/download/**` deaktiviert sein.

### 7.3 Statuslogik

```
1. Manifest lookup; fehlt → 404.
2. If-Range vorhanden UND Range vorhanden:
     Wert vergleicht sich (byte-genau) mit aktuellem ETag oder Last-Modified?
       nein → behandle Request, als wäre kein Range-Header gesetzt (→ 200 voll).
3. Kein Range-Header → 200, Content-Length: totalSize, kompletter Body (bei HEAD: kein Body).
4. Range-Header vorhanden → §7.4.
```

Bedingte Requests (`If-None-Match`/`If-Modified-Since` → `304`) KÖNNEN unterstützt werden, sind aber für Downloads nicht erforderlich.

### 7.4 Range-Parsing

Unterstützt wird genau **eine** Byte-Range (das deckt alle Browser und Download-Manager ab):

| Range-Header | Verhalten |
|---|---|
| `bytes=A-B`, `0 ≤ A ≤ B` | 206; geliefert wird `[A, min(B, total-1)]` |
| `bytes=A-` | 206; `[A, total-1]` |
| `bytes=-N`, `N > 0` | 206; letzte `min(N, total)` Bytes |
| `A ≥ total` (bei `A-B`/`A-`) | **416**, Header `Content-Range: bytes */<total>` |
| mehrere Ranges, andere Unit, syntaktisch ungültig | Range-Header ignorieren → **200** voll |

Antwort 206 enthält zusätzlich: `Content-Range: bytes A-B/<total>` und `Content-Length: B-A+1`.

### 7.5 HEAD

Identische Header wie GET (inkl. `Content-Length`, bei Range-HEAD inkl. `Content-Range`), kein Body. HEAD MUSS billig sein (keine Datei-Zugriffe).

### 7.6 Nebenläufigkeit und Timeouts

* Downloads laufen blockierend auf einem **dedizierten, begrenzten** Thread-Pool (konfigurierbar, Default 32) ODER über Servlet-3.1-Async — nicht auf dem allgemeinen Request-Pool, damit Langläufer die API nicht aushungern.
* Es DÜRFEN keine Gesamt-Request-Timeouts greifen (50 GB @ 100 Mbit/s ≈ 1,2 h). Zulässig und erwünscht ist ein **Idle**-Timeout (keine Schreib-Fortschritte für > 5 min → Verbindung schließen). Framework-/Container-Defaults (z. B. Tomcat `asyncTimeout`, Spring `spring.mvc.async.request-timeout`) MÜSSEN entsprechend konfiguriert werden.
* Optional (KANN): Limit gleichzeitiger Downloads pro Client-IP (Default 4), Antwort `429` darüber.

### 7.7 Konsistenz bei geänderten Quelldaten

Vor jedem `FILE`-Segment prüft die Engine Größe und mtime gegen das Manifest (§6.3). Bei Abweichung:

* Vor dem ersten gesendeten Byte: `503` mit Klartext-Body „Projekt wird gerade aktualisiert".
* Mitten im Stream: Verbindung **abbrechen** (TCP-Reset via close ohne sauberes Ende) — der Client sieht einen Übertragungsfehler und startet/resumt; beim Resume schlägt dann `If-Range` fehl (neuer ETag) und der Client beginnt sauber neu. Es DÜRFEN NIEMALS Bytes aus einem Mix von altem und neuem Datenstand geliefert werden.
* Zusätzlich Log-Level WARN + Metrik (§10.3); das Projekt SOLL bis zum Neu-Indexieren automatisch offline genommen werden.

Betriebsregel (dokumentieren, nicht erzwingbar): Projekte werden nie in place geändert — Aktualisierung = neues Verzeichnis/neue Version + Indexer-Lauf + Manifest-Tausch.

---

## 8. HTTP-Spezifikation: Einzeldatei-Download

```
GET|HEAD /download/{projectId}/{fileName}
```

* Auflösung: `fileName` MUSS exakt einem `files[].name` des Manifests entsprechen (Map-Lookup), sonst `404`. `SHA256SUMS.txt` wird ebenfalls angeboten (generierter Inhalt).
* Header wie §7.2, außer: `Content-Type: application/octet-stream`, `Content-Disposition: attachment; filename="<fileName>"`.
* ETag pro Datei: `"\"f1-" + sha256hex[0..31] + "\""` (aus dem Manifest — keine Laufzeit-Hashes).
* Range-/If-Range-/HEAD-/Timeout-Semantik identisch §7.3–7.7; die „Layout-Tabelle" ist trivial (ein FILE-Segment).
* Alternativ KANN die Auslieferung der Einzeldateien an nginx delegiert werden (`X-Accel-Redirect` auf ein internes Location mit `internal;` + Alias auf `storageRoot`) — dann liefert nginx Range/sendfile selbst. Die Backend-Route MUSS trotzdem existieren und die ETag-/404-Logik besitzen. Entscheidung dem Umsetzungsteam überlassen; Abnahmekriterien (§14) gelten für beide Varianten.

---

## 9. Indexer

### 9.1 Ablauf

```
für jedes Verzeichnis D unter storageRoot (Name matcht §4.1-Regex):
  Dateien einsammeln (nur reguläre Dateien, keine Symlinks, kein Rekursieren
    in Unterverzeichnisse — Unterverzeichnisse → Fehler für dieses Projekt)
  validieren: Namens-Regex, size ∈ (0, 0xFFFFFFFF), Anzahl ≤ 65534
  sortieren (byteweise UTF-8, §4.2)
  je Datei in EINEM sequentiellen Lesedurchlauf CRC-32 und SHA-256 berechnen
    (ein Read-Stream, beide Digests parallel füttern; Puffer ≥ 1 MiB)
  SHA256SUMS-Inhalt bauen → size + crc32 → sha256sumsEntry
  projectTimestamp = max(mtime aller Dateien), UTC, sekundengenau
  Manifest nach <projectId>.manifest.json.tmp schreiben, fsync, atomar
    per ATOMIC_MOVE auf <projectId>.manifest.json umbenennen
```

### 9.2 Eigenschaften

* **Inkrementell:** Existiert bereits ein Manifest und stimmen für jede Datei `size` und `mtimeEpochMs` überein und ist die Dateimenge identisch → Projekt überspringen. Sonst komplettes Projekt neu hashen (kein partielles Mischen).
* **Performance-Erwartung:** 2 TB einmalig lesen; bei ~200 MB/s Storage-Durchsatz ≈ 3 h. CRC32+SHA256 sind auf moderner Hardware nicht der Flaschenhals (SHA-256 mit JDK ≥ 17 nutzt Intrinsics). KANN mit N parallelen Projekt-Workern laufen (Default 2, um das Storage nicht zu sättigen).
* **Aufruf:** CLI (`java -jar indexer.jar --storage-root ... --manifest-root ... [--project Projekt_A]`) und/oder Admin-Endpoint. Exit-Code ≠ 0, wenn mindestens ein Projekt fehlschlug; Fehlerliste auf stderr.
* Der Indexer DARF NICHT in die Projektverzeichnisse schreiben (Manifeste liegen außerhalb von `storageRoot`).

---

## 10. Deployment und Betrieb

### 10.1 nginx-Reverse-Proxy (empfohlen)

* TLS-Terminierung; HTTP/1.1 zum Backend (`proxy_http_version 1.1`).
* Für `/download/**`: `proxy_buffering off; proxy_request_buffering off; proxy_read_timeout 300s; gzip off;` — nginx darf Range-Header und Antworten unverändert durchreichen (`proxy_set_header Range $http_range;` ist Default-Verhalten, nichts strippen; `proxy_cache` für Downloads AUS).
* `client_max_body_size` irrelevant (nur GET/HEAD).

### 10.2 Konfigurationsparameter (Backend)

| Parameter | Default | Bedeutung |
|---|---|---|
| `storageRoot` | – (Pflicht) | Wurzel der Projektverzeichnisse |
| `manifestRoot` | – (Pflicht) | Verzeichnis der Manifeste |
| `downloadThreads` | 32 | dedizierter Download-Pool (§7.6) |
| `idleTimeout` | 5 min | Schreib-Idle-Timeout (§7.6) |
| `maxDownloadsPerIp` | 4 (0 = aus) | §7.6 |

### 10.3 Observability

* Access-Log pro Download-Request: projectId, Status, Range (from–to), gesendete Bytes, Dauer, Client-Abbruch ja/nein.
* Metriken (Micrometer o. ä.): aktive Downloads, Bytes/s gesamt, 416/503/Stale-Ereignisse (§7.7), Downloads pro Projekt.

---

## 11. Frontend (Downloadseite)

Minimalistisch, statisch, vom selben Backend ausgeliefert:

* `GET /api/projects` → `[{ "projectId", "displayName", "totalSize", "fileCount", "projectTimestamp" }]`
* `GET /api/projects/{projectId}` → Manifest-Auszug: Dateiliste mit `name`, `size`, `sha256`; `totalSize`; Download-URLs.
* Seite zeigt pro Projekt: Namen, Gesamtgröße human-readable, Button **„Projekt herunterladen (42,3 GB)"** (`/download/{id}.zip`), aufklappbare Einzeldateiliste mit Größe + Einzeldatei-Link + kopierbarem SHA-256.
* Hinweistexte (statisch): „Abgebrochene Downloads können Sie in der Download-Liste Ihres Browsers fortsetzen." sowie Empfehlung eines Entpackers (7-Zip) für sehr alte Systeme.
* Keine Frameworks erforderlich; eine einzelne HTML-Datei mit Vanilla-JS genügt (KANN).

---

## 12. Explizit außerhalb V1 (Ausblick)

* **Metalink (.meta4):** aus dem Manifest generierbar (`GET /download/{id}.meta4`), nützlich für Nutzer mit Download-Managern. Geringer Aufwand, V2.
* Auth (signierte, ablaufende Links), Download-Statistik-UI, Mehrfach-Storage/Mirrors.

---

## 13. Sicherheit

1. **Kein Pfad aus Nutzereingaben:** Storage-Pfade entstehen ausschließlich aus validierten Manifest-Daten (§4.2-Regexe) + Konfiguration. Request-Segmente werden nur als Map-Schlüssel verwendet. Damit ist Path-Traversal strukturell ausgeschlossen; zusätzlich MUSS der aufgelöste Pfad mit `Path.normalize()` + `startsWith(storageRoot)` verifiziert werden (Defense in depth).
2. Verzeichnis-Listings kommen nie aus dem Dateisystem, sondern aus dem ManifestStore.
3. Fehlerantworten enthalten keine Pfade/Stacktraces.
4. `X-Content-Type-Options: nosniff`; keine Auslieferung von Inhalten als `text/html`.

---

## 14. Teststrategie und Abnahmekriterien

### 14.1 Unit-Tests (Layout-Engine)

1. **Golden-Bytes:** Für ein Mini-Manifest (3 Dateien, wenige Bytes) wird das komplette virtuelle ZIP erzeugt und gegen eine eingecheckte Golden-Datei byteverglichen. Erwartung: identisch — schlägt bei jeder Layout-Änderung an.
2. **Struktur-Roundtrip:** Generiertes Mini-ZIP mit `java.util.zip.ZipFile` UND Apache Commons Compress `ZipFile` öffnen; Einträge, Größen, CRCs, Inhalte verifizieren.
3. **Offset-Arithmetik:** Property-Test: für zufällige Manifeste (Dateianzahl 1–100, Größen 0–5 GiB simuliert, fester Seed) gilt `totalSize == Σ Segmente` und Segmente sind lückenlos/überlappungsfrei.

### 14.2 Range-Korrektheit (der entscheidende Test)

**Fuzz-Roundtrip:** Testprojekt (~200 MB, mehrere Dateien, Größen so gewählt, dass Segmentgrenzen getroffen werden). Referenz = einmaliger Voll-Stream als Datei. Dann ≥ 2000 zufällige Ranges (fester Seed) direkt gegen `VirtualZip.write` UND ≥ 200 über HTTP; jedes Ergebnis byteidentisch zum Referenz-Ausschnitt. Zusätzlich deterministische Kantenfälle: `0-0`, `total-1`–`total-1`, exakt Segmentgrenzen ±1, `bytes=-1`, `bytes=-total`, Range über LFH/Datei-Grenze, Range komplett im Tail.

### 14.3 HTTP-Konformität (Integrationstests)

| # | Test | Erwartung |
|---|---|---|
| 1 | `curl -sI …/P.zip` | 200-Header: `Content-Length` = totalSize, `Accept-Ranges: bytes`, starker ETag, `Content-Type: application/zip` |
| 2 | `curl -r 100-199` | 206, `Content-Range: bytes 100-199/<total>`, 100 Bytes, korrekt |
| 3 | `curl -r <total>-` | 416 mit `Content-Range: bytes */<total>` |
| 4 | `curl -r 0-99 -H 'If-Range: "<etag>"'` | 206 |
| 5 | `curl -r 0-99 -H 'If-Range: "falsch"'` | 200, kompletter Body |
| 6 | `Range: bytes=0-5,10-20` | 200, kompletter Body |
| 7 | Voll-Download, `sha256sum` | identisch mit Referenz aus §14.2 |
| 8 | Download unterbrechen (`curl -r 0-N`, dann `curl -r N+1-`), Teile konkatenieren | byteidentisch zum Voll-Download |
| 9 | Quelldatei während Streams austauschen (Testhook) | Verbindung wird abgebrochen; kein gemischter Inhalt (§7.7); Folge-Request 200/503 |
| 10 | HEAD auf ZIP und Einzeldatei | Header identisch zu GET, Body leer, < 50 ms |

### 14.4 Tool-Kompatibilität (manuell/CI-Container)

Ein reales Testprojekt > 5 GiB (damit ZIP64-Offsets > 4 GiB tatsächlich auftreten):

* `unzip -t P.zip` → „No errors detected".
* `7z t P.zip` → „Everything is Ok".
* Windows 10/11 Explorer: Öffnen + vollständiges Extrahieren fehlerfrei (manueller Abnahmetest).
* macOS Archive Utility: Extrahieren fehlerfrei (manuell, SOLL).
* Browser-Resume-Test (Chrome, Firefox, Edge): Download starten, Netz trennen, „Fortsetzen" in der Download-Liste → Download komplettiert, `SHA256SUMS.txt`-Prüfung der entpackten Dateien besteht (manueller Abnahmetest).

### 14.5 Nichtfunktionale Abnahme

* **Speicher:** Während eines 50-GB-Voll-Downloads bleibt der Heap-Zuwachs des Backends < 64 MiB (Messung via JFR/Metriken); keine `OutOfMemoryError` bei 20 parallelen Downloads.
* **Durchsatz:** Einzelner Voll-Download über Loopback (Backend + nginx) ≥ 500 MB/s, sofern das Storage dies hergibt; CPU-Last des Backends dabei < 1 Kern.
* **Storage-Overhead:** Zusätzlicher persistenter Platzbedarf der Gesamtlösung < 100 MB (Manifeste + Anwendung); keinerlei ZIP-Artefakte auf Platte (Verifikation per Dateisystem-Inspektion nach Testlauf).

### 14.6 Definition of Done

Alle MUSS-Anforderungen umgesetzt; §14.1–14.3 in CI grün; §14.4-Nachweise dokumentiert; §14.5 gemessen und protokolliert; Betriebsdoku (Indexer-Aufruf, Reload, Parameter §10.2) vorhanden.

---

## Anhang A: Referenzen

* PKWARE APPNOTE.TXT — .ZIP File Format Specification, Version 6.3.x (maßgeblich für alle Record-Layouts; bei Widerspruch zwischen dieser Spezifikation und APPNOTE gilt APPNOTE, Abweichung bitte melden).
* RFC 9110 (HTTP Semantics) §13–14 — Conditional Requests, Range Requests.
* Verhaltensreferenz: nginx `mod_zip` (https://github.com/evanmiller/mod_zip) — dieselbe Grundidee; diese Spezifikation ist davon unabhängig implementierbar.

## Anhang B: Beispiel-Layoutrechnung

Projekt `Projekt_A`, 2 Dateien: `chunk01.dat` (2 147 483 648 B), `chunk02.dat` (1 500 000 000 B). SHA256SUMS.txt-Inhalt: 2 Zeilen à (64 + 2 + 11 + 1) = 78 B → 156 B.

```
Pfadlängen: "Projekt_A/SHA256SUMS.txt" = 24, "Projekt_A/chunk01.dat" = 21, "Projekt_A/chunk02.dat" = 21

lfhOffset_0 = 0                     lfhLen_0 = 30+24 = 54    size_0 = 156
lfhOffset_1 = 0 + 54 + 156 = 210    lfhLen_1 = 30+21 = 51    size_1 = 2147483648
lfhOffset_2 = 210 + 51 + 2147483648 = 2147483909
                                    lfhLen_2 = 51            size_2 = 1500000000
cdOffset    = 2147483909 + 51 + 1500000000 = 3647483960
cdSize      = (46+24+12) + (46+21+12) + (46+21+12) = 82 + 79 + 79 = 240
zip64Eocd   @ 3647484200 ; Locator @ 3647484256 ; EOCD @ 3647484276
totalSize   = 3647484298
```

(Archiv < 4 GiB — die ZIP64-Records werden nach §5.2 trotzdem geschrieben; EOCD-Felder tragen hier noch echte 32-Bit-Werte gemäß §5.9.)

