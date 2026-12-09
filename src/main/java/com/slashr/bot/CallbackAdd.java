package com.slashr.bot;

import java.util.Optional;


/**
 * Payload do botão de escolha do /add: "add:<itadId>:<userId>".
 * como tem o userId, só permite clique de quem fez o pedido
 */
public record CallbackAdd(String itadId, long userId) {

    public static final String PREFIXO = "add";
    public static String formata(String itadId, long userId) {
        return CallbackJogo.formata(PREFIXO, itadId, userId);
    }

    public static Optional<CallbackAdd> parse(String data) {
        return CallbackJogo.parse(data, PREFIXO).map(jogo -> new CallbackAdd(jogo.itadId(), jogo.userId()));
    }
}
