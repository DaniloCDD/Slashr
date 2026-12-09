package com.slashr.bot;

import java.util.Optional;

/** Payload do botão de escolha do /preco: "preco:<itadId>:<userId>". */
record CallbackPreco(String itadId, long userId) {

    static final String PREFIXO = "preco";

    static String formata(String itadId, long userId) {
        return CallbackJogo.formata(PREFIXO, itadId, userId);
    }

    static Optional<CallbackPreco> parse(String data) {
        return CallbackJogo.parse(data, PREFIXO).map(jogo -> new CallbackPreco(jogo.itadId(), jogo.userId()));
    }
}
