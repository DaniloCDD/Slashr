package com.slashr.bot;

import java.util.Optional;

/**
 * Payload do botão de escolha do /remove: "rem:<itadId>:<userId>".
 * Mesmo formato do CallbackAdd.
 */
public record CallbackRemove(String itadId, long userId) {

    public static final String PREFIXO = "rem";


    public static String formata(String itadId, long userId) {
        return CallbackJogo.formata(PREFIXO, itadId, userId);
    }

    public static Optional<CallbackRemove> parse(String data) {
        return CallbackJogo.parse(data, PREFIXO).map(jogo -> new CallbackRemove(jogo.itadId(), jogo.userId()));
    }
}