package com.microdemo.catalog.domain;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IsbnTest {

    @Test
    void normalizesValidIsbn13() {
        assertThat(Isbn.of("978-0-13-235088-4").value()).isEqualTo("9780132350884");
        assertThat(Isbn.of("9780321125217").value()).isEqualTo("9780321125217");
    }

    @Test
    void normalizesValidIsbn10WithCheckDigitX() {
        assertThat(Isbn.of("0-8044-2957-x").value()).isEqualTo("080442957X");
    }

    @Test
    void rejectsBadChecksumsAndMalformedValues() {
        assertThatThrownBy(() -> Isbn.of("9780132350885"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Isbn.of("0804429570"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Isbn.of("not-an-isbn"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Isbn.of("----------"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
