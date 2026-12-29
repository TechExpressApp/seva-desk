package com.sevadesk.donors;

import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Bulk donation entry for administrators and treasurers: download the CSV template, fill it in, upload it for a
 * preview (nothing saved), then upload again with save=true to record the donations.
 */
@RestController
@RequestMapping("/api/donations/import")
@PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
class DonationImportController {

    static final long MAX_BYTES = 4L * 1024 * 1024;

    private final DonationImport importer;
    private final org.springframework.context.ApplicationEventPublisher events;

    DonationImportController(DonationImport importer, org.springframework.context.ApplicationEventPublisher events) {
        this.importer = importer;
        this.events = events;
    }

    @GetMapping("/template")
    ResponseEntity<byte[]> template() {
        return ResponseEntity.ok()
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename("sevadesk-donations-template.csv").build().toString())
                .body(DonationImport.template().getBytes(StandardCharsets.UTF_8));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    DonationImport.Result upload(@RequestPart("file") MultipartFile file,
                                 @RequestParam(defaultValue = "false") boolean save) throws IOException {
        if (file.isEmpty()) throw new DonationImport.ImportProblem("Choose a CSV file to upload.");
        if (file.getSize() > MAX_BYTES) throw new DonationImport.ImportProblem("The file is larger than 4 MB. Please split it.");
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase();
        if (name.endsWith(".xlsx") || name.endsWith(".xls")) {
            throw new DonationImport.ImportProblem("That is an Excel file. In Excel, choose File → Save As → "
                    + "\"CSV UTF-8 (Comma delimited)\" and upload the .csv file.");
        }
        var result = importer.run(file.getBytes(), save);
        if (save) events.publishEvent(new DonorTotalsChanged(com.sevadesk.platform.TenantContext.require().id()));
        return result;
    }

    @ExceptionHandler(DonationImport.ImportProblem.class)
    ResponseEntity<ProblemDetail> problem(DonationImport.ImportProblem e) {
        return ResponseEntity.badRequest().body(ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage()));
    }
}
