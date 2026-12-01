package io.github.jaeseongs95.sonarkotranslator.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

import org.junit.jupiter.api.Test;

class HashUtilsTest {

    @Test
    void computesDeterministicLowercaseSha256Hex() {
        assertEquals(
                "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                HashUtils.sha256("")
        );
        assertEquals(HashUtils.sha256(""), HashUtils.sha256(null));
        String ko = HashUtils.sha256("한국어 규칙 제목");
        assertEquals(64, ko.length());
        assertEquals(ko, HashUtils.sha256("한국어 규칙 제목"));
        assertNotEquals(ko, HashUtils.sha256("다른 제목"));
    }
}
