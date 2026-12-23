package org.radiomuseum.cohiradia.server.i18n;

import io.quarkus.qute.i18n.Message;
import io.quarkus.qute.i18n.MessageBundle;

/**
 * Page texts and mail subjects, used as {@code {msg:key}} in the templates. The texts are in
 * {@code messages/msg_en.properties} and {@code msg_de.properties}; every key needs both.
 */
@MessageBundle(locale = "en")
public interface Messages {

    @Message
    String localeTag();

    @Message
    String languageLabel();

    @Message
    String email();

    @Message
    String signIn();

    @Message
    String requestAccess();

    @Message
    String backToSignIn();

    @Message
    String checkMailbox();

    @Message
    String linkInvalid();

    @Message
    String loginIntro();

    @Message
    String sendLink();

    @Message
    String noAccessYet();

    @Message
    String loginSentText(long validMinutes);

    @Message
    String linkInvalidText();

    @Message
    String requestNewLink();

    @Message
    String accessSentText();

    @Message
    String accessSubmitted();

    @Message
    String accessSubmittedText();

    @Message
    String backToSite();

    @Message
    String tooManyRequests();

    @Message
    String tryAgainLater();

    @Message
    String signedIn();

    @Message
    String downloadStarts();

    @Message
    String downloadAgain();

    @Message
    String keepSignedIn(long rememberDays);

    @Message
    String accessConfirm();

    @Message
    String submitRequest();

    @Message
    String name();

    @Message
    String accessIntro();

    @Message
    String nameInvalid();

    @Message
    String emailInvalid();

    @Message
    String reasonInvalid(int maxReason);

    @Message
    String reasonLabel();

    @Message
    String alreadyAccess();

    @Message
    String recording();

    @Message
    String recordings();

    @Message
    String centerFrequency();

    @Message
    String sampleRate();

    @Message
    String recorded();

    @Message
    String recordingCount(int count);

    @Message
    String statistics();

    @Message
    String users();

    @Message
    String signOut();

    @Message
    String searchRecordings();

    @Message
    String parts();

    @Message
    String size();

    @Message
    String noMatch();

    @Message
    String allRecordings();

    @Message
    String totalSize();

    @Message
    String formatZip();

    @Message
    String singleDownload();

    @Message
    String formatWav();

    @Message
    String forSoftware();

    @Message
    String formatDat();

    @Message
    String openRequests();

    @Message
    String confirmedSubmitted();

    @Message
    String commentLabel();

    @Message
    String approve();

    @Message
    String reject();

    @Message
    String noOpenRequests();

    @Message
    String role();

    @Message
    String status();

    @Message
    String approvedBy();

    @Message
    String active();

    @Message
    String blocked();

    @Message
    String block();

    @Message
    String unblock();

    @Message
    String revokeAdmin();

    @Message
    String makeAdmin();

    @Message
    String createUser();

    @Message
    String create();

    @Message
    String decidedRequests();

    @Message
    String decision();

    @Message
    String comment();

    @Message
    String approvedBySmall();

    @Message
    String rejectedBySmall();

    @Message
    String errorLastAdmin();

    @Message
    String errorDecided();

    @Message
    String errorFailed();

    @Message
    String statsTitle();

    @Message
    String statsDays();

    @Message
    String statsAll();

    @Message
    String statsVolume();

    @Message
    String statsTimeline();

    @Message
    String statsHint();

    @Message
    String statsTotal();

    @Message
    String statsEmpty();

    @Message
    String close();

    @Message
    String statsWeek();

    @Message
    String statsPeriod();

    @Message
    String statsPreviousPeriod();

    @Message
    String statsNew();

    @Message
    String statsMonthly();

    @Message
    String statsWeekly();

    @Message
    String statsDaily();

    @Message
    String statsWholePeriod();

    @Message
    String statsInPeriod();

    @Message
    String statsByFormat();

    @Message
    String statsRemoveFilter();

    @Message
    String mailLoginLink();

    @Message
    String mailVerifyRequest();

    @Message
    String mailNewRequest();

    @Message
    String mailApproved();

    @Message
    String mailAlreadyApproved();

    @Message
    String mailRejected();

    @Message
    String navArchive();

    @Message
    String navDocumentation();

    @Message
    String imprint();
}
