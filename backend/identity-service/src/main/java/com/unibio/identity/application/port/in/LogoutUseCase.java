package com.unibio.identity.application.port.in;

public interface LogoutUseCase {

    void logout(String sessionToken);
}
