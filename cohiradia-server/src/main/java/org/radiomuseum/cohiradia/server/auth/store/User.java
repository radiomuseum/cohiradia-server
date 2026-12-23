package org.radiomuseum.cohiradia.server.auth.store;

import org.radiomuseum.cohiradia.server.i18n.Language;

/** An account. Every active user may browse and download, admins may additionally manage. Mails use the language. */
public record User(long id, String email, String name, boolean admin, boolean active, Language language,
                   String createdAt, String createdBy) {
}
