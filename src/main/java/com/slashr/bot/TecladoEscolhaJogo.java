package com.slashr.bot;

import com.slashr.collector.GameMatch;

import java.util.function.Function;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;


/**
 * Monta um conjunto de botões interativos no Telegram: um botão por jogo, mais "Cancelar".
 */
public final class TecladoEscolhaJogo {

    private static final int MAX_TEXTO = 60;

    private TecladoEscolhaJogo() {}

    public static Map<String, Object> monta(List<GameMatch> jogos, long userId) {
        return monta(jogos,userId, id -> CallbackAdd.formata(id, userId));
    }

    public static Map<String, Object> montaConsultaPreco(List<GameMatch> jogos, long userId) {
        return monta(jogos, userId, id -> CallbackPreco.formata(id, userId));
    }

    public static Map<String, Object> montaRemocao(List<GameMatch> jogos, long userId) {
        return monta(jogos,userId, id -> CallbackRemove.formata(id, userId));
    }

    private static Map<String, Object> monta(List<GameMatch> jogos, long userId ,Function<String, String> formatador) {
        List<List<Map<String, Object>>> linhas = new ArrayList<>();
        for (GameMatch jogo : jogos) {
            linhas.add(List.of(Map.of(
                    "text", cortar(jogo.nomeJogo()),
                    "callback_data", formatador.apply(jogo.id()))));
        }
        linhas.add(List.of(Map.of(
                "text", "Cancelar",
                "callback_data", CallbackCancelar.formata(userId))));
        return Map.of("inline_keyboard", linhas);
    }

    //títulos longos são cortados em 60 caracteres
    private static String cortar(String titulo) {
        return titulo.length() <= MAX_TEXTO ? titulo : titulo.substring(0, MAX_TEXTO - 1) + "…";
    }

}
