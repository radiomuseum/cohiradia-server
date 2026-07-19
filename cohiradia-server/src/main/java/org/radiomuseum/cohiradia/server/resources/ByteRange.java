package org.radiomuseum.cohiradia.server.resources;

import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;

import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

/**
 * Single HTTP byte range (RFC 9110) against a resource of known total length; both bounds are
 * inclusive. {@link #resolve} implements the request semantics used by the file endpoints: only
 * single {@code bytes} ranges are honored, everything else falls back to the full resource — which
 * is always a legal answer to a Range request.
 */
record ByteRange(long start, long end, long total) {

    private static final Pattern SINGLE_RANGE = Pattern.compile("bytes=(\\d*)-(\\d*)");

    long length() {
        return end - start + 1;
    }

    /** True when the range spans the whole resource, i.e. the response is a complete download. */
    boolean coversEverything() {
        return start == 0 && end == total - 1;
    }

    String contentRange() {
        return "bytes %d-%d/%d".formatted(start, end, total);
    }

    /**
     * Resolves the {@code Range}/{@code If-Range} headers of a request to at most one satisfiable
     * range. Returns null when the full resource should be served instead: no Range header, invalid
     * syntax, multi-range lists, or an {@code If-Range} validator that does not match the current
     * Last-Modified (the resource changed — resuming an old download would corrupt the result).
     *
     * @throws WebApplicationException 416 with {@code Content-Range: bytes *}{@code /total} when
     *                                 the range is syntactically valid but lies outside the resource
     */
    static ByteRange resolve(String rangeHeader, String ifRangeHeader, long total, long lastModifiedMillis) {
        if (rangeHeader == null || !lastModifiedMatches(ifRangeHeader, lastModifiedMillis)) {
            return null;
        }
        var matcher = SINGLE_RANGE.matcher(rangeHeader.trim());
        if (!matcher.matches()) {
            return null;
        }
        var from = matcher.group(1);
        var to = matcher.group(2);
        if (from.isEmpty() && to.isEmpty()) {
            return null;
        }
        long start;
        long end;
        try {
            if (from.isEmpty()) {
                // Suffix range: the last n bytes.
                long n = Long.parseLong(to);
                if (n == 0) {
                    throw notSatisfiable(total);
                }
                start = Math.max(0, total - n);
                end = total - 1;
            } else {
                start = Long.parseLong(from);
                if (to.isEmpty()) {
                    end = total - 1;
                } else {
                    long rawEnd = Long.parseLong(to);
                    if (rawEnd < start) {
                        return null; // syntactically invalid range set — must be ignored
                    }
                    end = Math.min(rawEnd, total - 1);
                }
            }
        } catch (NumberFormatException e) {
            return null; // absurdly long digit sequences — treat as invalid and serve everything
        }
        if (start >= total) {
            throw notSatisfiable(total);
        }
        return new ByteRange(start, end, total);
    }

    /**
     * True when there is no {@code If-Range} condition or its validator matches the resource's
     * Last-Modified (second precision). ETag validators are never emitted by the file endpoints, so
     * any unparseable value counts as mismatch and forces a full response.
     */
    private static boolean lastModifiedMatches(String ifRangeHeader, long lastModifiedMillis) {
        if (ifRangeHeader == null || ifRangeHeader.isBlank()) {
            return true;
        }
        try {
            var validator = ZonedDateTime.parse(ifRangeHeader.trim(), DateTimeFormatter.RFC_1123_DATE_TIME);
            return validator.toEpochSecond() == lastModifiedMillis / 1000;
        } catch (Exception e) {
            return false;
        }
    }

    private static WebApplicationException notSatisfiable(long total) {
        return new WebApplicationException(Response
                .status(Response.Status.REQUESTED_RANGE_NOT_SATISFIABLE)
                .header("Content-Range", "bytes */" + total)
                .build());
    }
}
