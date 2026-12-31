package com.sevadesk.sadhana;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

/** Sadhana reports for the temple's administrators only: the answers are personal. */
@RestController
@RequestMapping("/api/sadhana-reports")
@PreAuthorize("hasRole('ADMIN')")
class SadhanaController {

    private final SadhanaReports reports;

    SadhanaController(SadhanaReports reports) {
        this.reports = reports;
    }

    @GetMapping
    List<SadhanaReports.Report> list(@RequestParam int year, @RequestParam int month) {
        if (year < 2000 || year > 2100 || month < 1 || month > 12) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Choose a month and year.");
        }
        return reports.list(YearMonth.of(year, month));
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@PathVariable UUID id) {
        if (!reports.delete(id)) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Report not found");
    }
}
