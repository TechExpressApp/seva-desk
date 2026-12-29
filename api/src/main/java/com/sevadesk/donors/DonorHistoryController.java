package com.sevadesk.donors;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Giving from earlier years, on the Donors page: totals loaded from before SevaDesk (treasurers and administrators)
 * and archiving a finished year (administrators only).
 */
@RestController
@RequestMapping("/api/donor-history")
@PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
class DonorHistoryController {

    /** Earlier-year totals by year: loaded (IMPORT) or from an archived year (ARCHIVE). */
    record YearTotal(int year, String source, int donors, BigDecimal amount) {}

    private final PriorTotalsImport importer;
    private final DonationArchive archive;
    private final JdbcTemplate jdbc;
    private final org.springframework.context.ApplicationEventPublisher events;

    DonorHistoryController(PriorTotalsImport importer, DonationArchive archive, JdbcTemplate jdbc,
                           org.springframework.context.ApplicationEventPublisher events) {
        this.importer = importer;
        this.archive = archive;
        this.jdbc = jdbc;
        this.events = events;
    }

    /** Life membership and other totals-based features catch up (after the change is saved). */
    private void totalsChanged() {
        events.publishEvent(new DonorTotalsChanged(com.sevadesk.platform.TenantContext.require().id()));
    }

    @GetMapping("/years")
    List<YearTotal> years() {
        return jdbc.query("""
                select year, source, count(*) as donors, sum(amount) as amount
                from donor_year_total group by year, source order by year desc, source""",
                (rs, i) -> new YearTotal(rs.getInt("year"), rs.getString("source"), rs.getInt("donors"), rs.getBigDecimal("amount")));
    }

    // ---- totals from before SevaDesk ----

    @GetMapping("/import/template")
    ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("sevadesk-previous-years-template.csv").build().toString())
                .body(PriorTotalsImport.template().getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping(path = "/import", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    PriorTotalsImport.Result upload(@RequestPart("file") MultipartFile file, @RequestParam(defaultValue = "false") boolean save,
                                    @AuthenticationPrincipal Jwt jwt) throws IOException {
        if (file.isEmpty()) throw new DonationImport.ImportProblem("Choose a CSV file to upload.");
        if (file.getSize() > DonationImportController.MAX_BYTES) throw new DonationImport.ImportProblem("The file is larger than 4 MB. Please split it.");
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (name.endsWith(".xlsx") || name.endsWith(".xls")) {
            throw new DonationImport.ImportProblem("That is an Excel file. In Excel, choose File → Save As → "
                    + "\"CSV UTF-8 (Comma delimited)\" and upload the .csv file.");
        }
        var result = importer.run(file.getBytes(), save, who(jwt));
        if (save) totalsChanged();
        return result;
    }

    /** Takes back the totals loaded for a year (e.g. a wrong file); archived totals stay. */
    @DeleteMapping("/import/{year}")
    @PreAuthorize("hasRole('ADMIN')")
    Map<String, Integer> removeImported(@PathVariable int year) {
        return Map.of("removed", jdbc.update("delete from donor_year_total where year = ? and source = 'IMPORT'", year));
    }

    // ---- archiving a finished year ----

    @GetMapping("/archives")
    List<DonationArchive.Archived> archives() {
        return archive.list();
    }

    @GetMapping("/archives/{year}/preview")
    @PreAuthorize("hasRole('ADMIN')")
    DonationArchive.Preview preview(@PathVariable int year) {
        return archive.preview(year);
    }

    @PostMapping("/archives/{year}")
    @PreAuthorize("hasRole('ADMIN')")
    DonationArchive.Archived archive(@PathVariable int year, @RequestParam int confirm, @AuthenticationPrincipal Jwt jwt) {
        if (confirm != year) throw new IllegalArgumentException("Type the year to confirm.");
        return archive.archive(year, who(jwt));
    }

    @GetMapping("/archives/{year}/csv")
    ResponseEntity<Resource> csv(@PathVariable int year) {
        Path f = archive.file(year);
        if (f == null) {
            throw new IllegalStateException("The " + year + " archive file isn't on the server any more. "
                    + "Look for it in the server's backup folder (donation-archives).");
        }
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(f.getFileName().toString()).build().toString())
                .body(new FileSystemResource(f));
    }

    @ExceptionHandler(DonationImport.ImportProblem.class)
    ResponseEntity<ProblemDetail> problem(DonationImport.ImportProblem e) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    ProblemDetail conflict(IllegalStateException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }

    @ExceptionHandler(UncheckedIOException.class)
    ProblemDetail io(UncheckedIOException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
    }

    private static String who(Jwt jwt) {
        if (jwt == null) return null;
        String email = jwt.getClaimAsString("email");
        return email == null ? jwt.getSubject() : email;
    }
}
