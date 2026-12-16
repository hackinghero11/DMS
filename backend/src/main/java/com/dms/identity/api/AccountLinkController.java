package com.dms.identity.api;

import com.dms.identity.application.AccountLinks;
import com.dms.identity.application.AccountLinks.Purpose;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth")
@ResponseStatus(HttpStatus.NO_CONTENT)
class AccountLinkController {
    private final AccountLinks links;
    AccountLinkController(AccountLinks links) { this.links = links; }

    @Parameter(name="X-CSRF-TOKEN", in=ParameterIn.HEADER, required=true)
    @PostMapping("/verification/request")
    void resend(@Valid @RequestBody Address body, HttpServletRequest request) {
        links.request(body.email(), Purpose.VERIFY, request.getRemoteAddr());
    }

    @Parameter(name="X-CSRF-TOKEN", in=ParameterIn.HEADER, required=true)
    @PostMapping("/password/request")
    void forgot(@Valid @RequestBody Address body, HttpServletRequest request) {
        links.request(body.email(), Purpose.RESET, request.getRemoteAddr());
    }

    @Parameter(name="X-CSRF-TOKEN", in=ParameterIn.HEADER, required=true)
    @PostMapping("/password/reset")
    void reset(@Valid @RequestBody Confirmation body, HttpServletRequest request) {
        links.confirm(body.token(), body.password(), Purpose.RESET, request.getRemoteAddr());
    }

    @Parameter(name="X-CSRF-TOKEN", in=ParameterIn.HEADER, required=true)
    @PostMapping("/verification/confirm")
    void verify(@Valid @RequestBody Confirmation body, HttpServletRequest request) {
        links.confirm(body.token(), body.password(), Purpose.VERIFY, request.getRemoteAddr());
    }

    record Address(@NotBlank @Email @Size(max=254) String email) { }
    record Confirmation(@NotNull @Pattern(regexp="[A-Za-z0-9_-]{43}") String token,
                        @NotNull @Size(min=12,max=72) String password) {
        @Override public String toString() { return "Confirmation[redacted]"; }
    }
}
