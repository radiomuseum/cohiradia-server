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
    String accessSentText(long validHours);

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
    String approve();

    @Message
    String reject();

    @Message
    String blocked();

    @Message
    String block();

    @Message
    String unblock();

    @Message
    String deleteUser();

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

    @Message
    String stepsLabel();

    @Message
    String stepRequest();

    @Message
    String stepConfirm();

    @Message
    String stepReview();

    @Message
    String checkInput();

    @Message
    String emailHelp();

    @Message
    String reasonHelp();

    @Message
    String haveAccess();

    @Message
    String mailHint();

    @Message
    String correctAddress();

    @Message
    String accessConfirmText();

    @Message
    String loginConfirmText();

    @Message
    String keepSignedInHint();

    @Message
    String sending();

    @Message
    String pleaseWait();

    @Message
    String submittedOn();

    @Message
    String rejectReason();

    @Message
    String sendRejection();

    @Message
    String cancel();

    @Message
    String person();

    @Message
    String searchUsers();

    @Message
    String noUserMatch();

    @Message
    String createUserHint();

    @Message
    String adminHint();

    @Message
    String mailLanguage();

    @Message
    String askBlock();

    @Message
    String askDelete();

    @Message
    String askMakeAdmin();

    @Message
    String askRevokeAdmin();

    @Message
    String doneApproved();

    @Message
    String doneRejected();

    @Message
    String doneCreated();

    @Message
    String doneBlocked();

    @Message
    String doneUnblocked();

    @Message
    String doneDeleted();

    @Message
    String doneAdmin();

    @Message
    String doneNoAdmin();

    @Message
    String you();

    @Message
    String edit();

    @Message
    String save();

    @Message
    String actionsFor(String name);

    @Message
    String lastSignIn();

    @Message
    String neverSignedIn();

    @Message
    String accessSince();

    @Message
    String bySetup();

    @Message
    String byScript();

    @Message
    String byPerson(String name);

    @Message
    String approved();

    @Message
    String rejected();

    @Message
    String mailLanguageHint();

    @Message
    String doneEdited();

    @Message
    String storedData();

    @Message
    String attachments();
}
