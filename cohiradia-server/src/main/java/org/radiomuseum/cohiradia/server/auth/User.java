package org.radiomuseum.cohiradia.server.auth;

/** An account. Every active user may browse and download, admins may additionally manage. */
public record User(long id, String email, String name, boolean admin, boolean active,
                   String createdAt, String createdBy) {
}
