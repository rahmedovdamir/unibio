package com.unibio.attendance.adapter.in.web;

import com.unibio.attendance.application.ScheduleService;
import com.unibio.attendance.domain.Actor;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
class ScheduleController {
    private final ScheduleService schedules;

    @GetMapping("/api/v1/schedule")
    ScheduleService.View schedule(@AuthenticationPrincipal Actor actor,
                                  @RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        return schedules.schedule(actor, from, to);
    }
}
