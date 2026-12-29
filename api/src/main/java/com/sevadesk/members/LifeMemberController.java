package com.sevadesk.members;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Life members for the temple's administrators and treasurers. Members can't be removed. */
@RestController
@RequestMapping("/api/life-members")
@PreAuthorize("hasAnyRole('ADMIN','TREASURER')")
class LifeMemberController {

    record Page(List<LifeMembers.Member> members, BigDecimal limit) {}

    record AddForm(@NotNull UUID contactId, LocalDate memberSince, @Size(max = 500) String note) {}

    private final LifeMembers members;

    LifeMemberController(LifeMembers members) {
        this.members = members;
    }

    @GetMapping
    Page list(@RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "false") boolean removed) {
        return new Page(members.list(q, removed), members.limit());
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    void add(@Valid @RequestBody AddForm f, @AuthenticationPrincipal Jwt jwt) {
        members.add(f.contactId(), f.memberSince(), f.note() == null || f.note().isBlank() ? null : f.note().strip(), who(jwt));
    }

    record IdForm(@NotNull @Size(max = 30) String memberId) {}

    /** Life membership is for life: there is no removing a member. Corrects a member's ID (e.g. an existing card). */
    @PutMapping("/{contactId}/member-id")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void setMemberId(@PathVariable UUID contactId, @Valid @RequestBody IdForm f) {
        members.setMemberId(contactId, f.memberId());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ProblemDetail badRequest(IllegalArgumentException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    private static String who(Jwt jwt) {
        if (jwt == null) return null;
        String email = jwt.getClaimAsString("email");
        return email == null ? jwt.getSubject() : email;
    }
}
