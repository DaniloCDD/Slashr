package com.slashr.service;

import com.slashr.collector.Offer;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static com.slashr.service.MensagemPreco.dinheiro;

/**
 * Monta o texto HTML da mensagem de promoção enviada ao grupo.
 */
public final class MensagemPromocao {

    public record Mencao(long telegramUserId, String firstName, String username) {}

    private MensagemPromocao() {}

    public static String formata(Offer o, BigDecimal menorHistorico, List<Mencao> mencoes) {
        StringBuilder sb = new StringBuilder();
        sb.append("🔥 <b>").append(escapa(o.nomeJogo())).append("</b> está em promoção na Steam!\n");
        sb.append("💰 ").append(dinheiro(o.preco(), o.moeda()))
          .append(" (-").append(o.desconto()).append("%)")
          .append(" — antes ").append(dinheiro(o.precoNormal(), o.moeda())).append('\n');

        if (menorHistorico == null) {
            sb.append("📉 Menor preço histórico: sem dados\n");
        } else {
            sb.append("📉 Menor preço histórico: ").append(dinheiro(menorHistorico, o.moeda())).append('\n');
            Optional<Veredito> v = CalculadoraVeredito.calcula(o.preco(), menorHistorico, o.precoNormal());
            v.ifPresent(x -> sb.append(x.emoji()).append(" <b>").append(x.rotulo()).append("</b>")
                    .append(" — ").append(distancia(o.preco(), menorHistorico, o.moeda())).append('\n'));

        }

        sb.append("🔗 <a href=\"").append(escapa(o.url())).append("\">Ver no IsThereAnyDeal</a>\n");

        if (mencoes != null && !mencoes.isEmpty()) {
            sb.append("👤 ");
            for (int i = 0; i < mencoes.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(mencao(mencoes.get(i)));
            }
            sb.append('\n');
        }
        sb.append("<i>Dados: IsThereAnyDeal</i>");
        return sb.toString();
    }

    static String distancia(BigDecimal preco, BigDecimal menor, String moeda) {
        if (preco.compareTo(menor) <= 0) return "no menor preço histórico";
        return dinheiro(preco.subtract(menor), moeda) + " acima do menor histórico";
    }

    static String mencao(Mencao m) {
        if (m.username() != null && !m.username().isBlank()) {
            return "@" + escapa(m.username());
        }
        String nome = (m.firstName() == null || m.firstName().isBlank()) ? "usuário" : m.firstName();
        return "<a href=\"tg://user?id=" + m.telegramUserId() + "\">" + escapa(nome) + "</a>";
    }

    // Escapa os caracteres especiais do parse_mode HTML do Telegram.
    static String escapa(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
