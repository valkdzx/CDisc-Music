package dev.valkdz.cdisc.audio.source;

public record DeviceCode(String userCode, String verificationUrl, int expiresInSeconds) {}
