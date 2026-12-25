package com.sevadesk.donors;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;
import java.util.UUID;

/**
 * Year-end donation letters on the Donors page. Administrators and treasurers download and email them; only
 * administrators change what the letter says and who signs it.
 */
@RestController
@RequestMapping("/api/tax-letters")
@PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
class TaxLetterController {

    record SettingsForm(@Size(max = 200) String legalName, @Size(max = 20) String ein, @Size(max = 300) String address,
                        @Size(max = 120) String signerName, @Size(max = 120) String signerTitle,
                        @Size(max = 2000) String intro, @Size(max = 2000) String taxStatus,
                        @Size(max = 2000) String goodsStatement) {}

    record YearView(int year, List<TaxLetters.Donor> donors, boolean emailEnabled, List<String> missing) {}

    private static final long MAX_SIGNATURE_BYTES = 1024 * 1024;

    private final TaxLetters letters;
    private final com.sevadesk.platform.Mailer mailer;

    TaxLetterController(TaxLetters letters, com.sevadesk.platform.Mailer mailer) {
        this.letters = letters;
        this.mailer = mailer;
    }

    @GetMapping("/settings")
    TaxLetters.Settings settings() {
        return letters.settings();
    }

    @PutMapping("/settings")
    @PreAuthorize("hasRole('ADMIN')")
    TaxLetters.Settings saveSettings(@Valid @RequestBody SettingsForm f) {
        return letters.saveSettings(new TaxLetters.SettingsForm(f.legalName(), f.ein(), f.address(), f.signerName(),
                f.signerTitle(), f.intro(), f.taxStatus(), f.goodsStatement()));
    }

    /** The signer's signature: a PNG or JPEG image up to 1 MB (a scan or photo of the signature on white paper). */
    @PutMapping("/settings/signature")
    @PreAuthorize("hasRole('ADMIN')")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void saveSignature(@RequestPart("file") MultipartFile file) throws IOException {
        String type = file.getContentType();
        if (!"image/png".equals(type) && !"image/jpeg".equals(type)) {
            throw new IllegalArgumentException("Upload the signature as a PNG or JPEG image.");
        }
        if (file.getSize() > MAX_SIGNATURE_BYTES) throw new IllegalArgumentException("The signature image must be under 1 MB.");
        letters.saveSignature(file.getBytes(), type);
    }

    @GetMapping("/settings/signature")
    ResponseEntity<byte[]> signature() {
        var sig = letters.signature().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No signature yet"));
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(sig.getKey())).body(sig.getValue());
    }

    @GetMapping("/{year}")
    YearView year(@PathVariable int year) {
        return new YearView(check(year), letters.donors(year), mailer.enabled(), letters.settings().missing());
    }

    @GetMapping("/{year}/pdf")
    ResponseEntity<byte[]> allPdf(@PathVariable int year) {
        return pdf(letters.pdfAll(check(year)), "donation-letters-" + year + ".pdf");
    }

    @GetMapping("/{year}/{contactId}/pdf")
    ResponseEntity<byte[]> onePdf(@PathVariable int year, @PathVariable UUID contactId) {
        return pdf(letters.pdf(check(year), contactId), "donation-letter-" + year + ".pdf");
    }

    @PostMapping("/{year}/{contactId}/email")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void email(@PathVariable int year, @PathVariable UUID contactId, @AuthenticationPrincipal Jwt jwt) {
        letters.email(check(year), contactId, who(jwt));
    }

    /** Emails every donor with an email address; those already emailed for the year are skipped unless resend. */
    @PostMapping("/{year}/email-all")
    TaxLetters.Sent emailAll(@PathVariable int year, @RequestParam(defaultValue = "false") boolean resend,
                             @AuthenticationPrincipal Jwt jwt) {
        return letters.emailAll(check(year), resend, who(jwt));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    /** Settings incomplete */
    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail notReady(IllegalStateException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    /** The mail server refused or email isn't set up */
    @ExceptionHandler(com.sevadesk.platform.Mailer.MailSendFailed.class)
    ProblemDetail mailFailed(com.sevadesk.platform.Mailer.MailSendFailed e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_GATEWAY, "The email could not be sent: " + e.getMessage());
    }

    private static int check(int year) {
        if (year < 2000 || year > 2100) throw new IllegalArgumentException("Choose a year between 2000 and 2100.");
        return year;
    }

    private static ResponseEntity<byte[]> pdf(byte[] body, String fileName) {
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(fileName).build().toString())
                .body(body);
    }

    private static String who(Jwt jwt) {
        if (jwt == null) return null;
        String email = jwt.getClaimAsString("email");
        return email == null ? jwt.getSubject() : email;
    }
}
