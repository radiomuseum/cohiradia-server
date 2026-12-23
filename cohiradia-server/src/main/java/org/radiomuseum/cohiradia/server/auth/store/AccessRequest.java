package org.radiomuseum.cohiradia.server.auth.store;

import org.radiomuseum.cohiradia.server.i18n.Language;

/** An application for access; only visible to admins once the e-mail address is confirmed. */
public record AccessRequest(long id, String email, String name, String reason, Status status, Language language,
                            String createdAt, String decidedAt, String decidedBy, String comment) {

    public enum Status { UNVERIFIED, PENDING, APPROVED, REJECTED }
}
