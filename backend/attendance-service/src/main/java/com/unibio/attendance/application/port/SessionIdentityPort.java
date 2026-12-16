package com.unibio.attendance.application.port;

import com.unibio.attendance.domain.Actor;
import java.util.Optional;

public interface SessionIdentityPort { Optional<Actor> resolve(String token); }
