package com.slashr.bot;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CallbackPrecoTest {

    private static final String ID = "018d937f-1b2c-7a3d-8e4f-5a6b7c8d9e0f";

    @Test
    void preservaFormatoDosBotoesDePreco() {
        String data = "preco:" + ID + ":42";

        assertThat(CallbackPreco.formata(ID, 42)).isEqualTo(data);
        assertThat(CallbackPreco.parse(data)).contains(new CallbackPreco(ID, 42));
    }

    @Test
    void rejeitaBotoesDeOutrosComandosEDadosInvalidos() {
        assertThat(CallbackPreco.parse("add:" + ID + ":42")).isEmpty();
        assertThat(CallbackPreco.parse("preco:sem-id:42")).isEmpty();
        assertThat(CallbackPreco.parse("preco:" + ID + ":abc")).isEmpty();
    }
}
