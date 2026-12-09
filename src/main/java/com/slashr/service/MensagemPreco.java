package com.slashr.service;

import com.slashr.collector.Offer;

import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Currency;
import java.util.Locale;

/** Formata o preço atual e o veredito de um jogo, usado pelo /list e pelo /preco. */
public final class MensagemPreco {

    private static final Locale PT_BR = Locale.of("pt", "BR");

    private MensagemPreco() {}

    /**
     * Resume um jogo em uma linha, como "R$ 12,00 — 🟢 Compre".
     * Sem oferta da Steam mostra "Sem preço na Steam"; sem dados para o veredito, "Sem veredito".
     *
     * @param historicoIndisponivel true quando a consulta do menor histórico falhou (diferente de não haver histórico)
     */
    public static String resumo(Offer oferta, BigDecimal menorHistorico, boolean historicoIndisponivel) {
        if (oferta == null) {
            return "Sem preço na Steam";
        }
        String veredito = historicoIndisponivel ? "Histórico indisponível agora"
                : CalculadoraVeredito.calcula(oferta.preco(), menorHistorico, oferta.precoNormal())
                .map(v -> v.emoji() + " " + v.rotulo())
                .orElse("Sem veredito");
        return dinheiro(oferta.preco(), oferta.moeda()) + " — " + veredito;
    }

    static String dinheiro(BigDecimal valor, String moeda) {
        NumberFormat nf = NumberFormat.getCurrencyInstance(PT_BR);
        try {
            nf.setCurrency(Currency.getInstance(moeda));
        } catch (IllegalArgumentException | NullPointerException e) {
            // Mantém o real quando a moeda é desconhecida.
        }
        return nf.format(valor).replace('\u00A0', ' ');
    }
}
