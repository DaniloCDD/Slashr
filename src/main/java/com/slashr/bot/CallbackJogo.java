package com.slashr.bot;

import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Formato e validação comuns dos botões que carregam um jogo: "<prefixo>:<itadId>:<userId>".
 */
record CallbackJogo(String itadId, long userId) {

    // O id do ITAD é um UUID em minúsculas.
    private static final Pattern UUID_CANONICO =
            Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    static String formata(String prefixo, String itadId, long userId) {
        if (itadId == null || !UUID_CANONICO.matcher(itadId.toLowerCase(Locale.ROOT)).matches()) {
            throw new IllegalArgumentException("id do ITAD inválido");
        }
        return prefixo + ":" + itadId.toLowerCase(Locale.ROOT) + ":" + userId;
    }

    static Optional<CallbackJogo> parse(String data, String prefixo) {
        if (data == null) return Optional.empty();
        String[] partes = data.split(":", -1);
        if (partes.length != 3 || !partes[0].equals(prefixo)) return Optional.empty();
        if (!UUID_CANONICO.matcher(partes[1]).matches()) return Optional.empty();
        try {
            return Optional.of(new CallbackJogo(partes[1], Long.parseLong(partes[2])));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }
}
