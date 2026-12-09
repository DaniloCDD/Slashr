package com.slashr.bot;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.slashr.service.TelegramService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import com.slashr.collector.GameMatch;
import com.slashr.collector.ItadException;
import com.slashr.collector.Offer;
import com.slashr.collector.PriceCollector;
import com.slashr.service.AlertaService;
import com.slashr.service.MensagemPreco;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Entrada do Telegram: faz long polling (getUpdates) em uma thread própria(independente) e
 * processa os comandos digitados e as interações com os menus do bot.
 * Só atende o chat de telegram.bot.allowed-chat-id;
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TelegramBot implements SmartLifecycle {

    // Máximo de caracteres de uma mensagem do Telegram.
    private static final int LIMITE_MENSAGEM = 4096;
    private static final String FALHA_ITAD = "O ITAD não respondeu agora. Tente de novo em instantes.";

    private static final String MENSAGEM_START = """
        Olá! Eu sou o <b>Slashr</b>.

        Eu acompanho os preços dos seus jogos na Steam e aviso aqui no grupo quando algum entrar em promoção. \
        Também comparo com o menor preço histórico para dizer se vale a pena comprar. \
        
        <b>Comandos:</b>
        
        /add &lt;nome do jogo&gt; — começa a acompanhar um jogo
        /list — mostra o preço e o veredito dos jogos que você acompanha
        /preco &lt;nome do jogo&gt; — consulta o preço e o veredito sem criar um alerta
        /remove [nome] — para de acompanhar um jogo (o nome é opcional)
        /start — mostra esta mensagem

        <i>Dados by IsThereAnyDeal</i>""";

    @Value("${telegram.bot.allowed-chat-id}")
    private String allowedChatId;

    private final TelegramService telegramService;
    private final ObjectMapper objectMapper;
    private final PriceCollector priceCollector;
    private final CacheBuscas cacheBuscas;
    private final AlertaService alertaService;

    private volatile boolean running = false;
    private Thread thread;

    // Offset do polling.
    // Fica só em memória, então, se reiniciar,
    // updates não confirmados podem chegar de novo (os comandos são idempotentes, então não é um problema).
    private long lastUpdateId = 0;

    @Override
    public void start() {
        if (allowedChatId.isBlank()) log.warn("allowed-chat-id vazio: o bot vai ignorar todas as mensagens");
        running = true;
        thread = new Thread(this::loop, "telegram-polling");
        thread.setDaemon(true);
        thread.start();
    }

    @Override
    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * Loop de polling.
     * Falhas usam backoff exponencial;
     * 429 respeita o retry_after; 409 indica outra instância ou webhook.
     */
    private void loop() {
        int falhas = 0;
        while (running) {
            try {
                JsonNode root = telegramService.getUpdates(lastUpdateId + 1);
                if (root == null || !root.path("ok").asBoolean()) {
                    log.warn("Resposta inválida do Telegram");
                    pausa(backoff(++falhas));
                    continue;
                }
                falhas = 0;
                for (JsonNode update : root.path("result")) {
                    processUpdate(update);
                }
            } catch (RestClientResponseException e) {
                if (e.getStatusCode().value() == 429) {
                    long segundos = retryAfter(e);
                    log.warn("Telegram pediu espera de {}s (429)", segundos);
                    pausa((segundos + 1) * 1000);
                } else if (e.getStatusCode().value() == 409) {
                    log.error("409 Conflict: outra instância está usando este token, ou há webhook configurado");
                    pausa(30_000);
                } else {
                    log.error("Telegram respondeu {}", e.getStatusCode());
                    pausa(backoff(++falhas));
                }
            } catch (RestClientException e) {
                if (!running) break;
                log.error("Falha de rede ({})", e.getClass().getSimpleName());
                pausa(backoff(++falhas));
            } catch (Exception e) {
                if (!running) break;
                log.error("Erro inesperado no loop ({})", e.getClass().getSimpleName());
                pausa(backoff(++falhas));
            }
        }
    }

    //vai dobrando o número até 60 seg, 1,2, 4, 8, ...
    private long backoff(int falhas) {
        return Math.min(1000L << Math.min(falhas - 1, 6), 60_000L);
    }

    private long retryAfter(RestClientResponseException e) {
        try {
            JsonNode body = objectMapper.readTree(e.getResponseBodyAsString());
            return body.path("parameters").path("retry_after").asLong(5);
        } catch (Exception ex) {
            return 5;
        }
    }

    private void processUpdate(JsonNode update) {
        long id = update.path("update_id").asLong();
        try {
            if (!chatPermitido(update)) {
                return;
            }
            handleUpdate(update);
        } catch (Exception e) {
            log.error("Falha ao tratar update {} ({})", id, e.getClass().getSimpleName());
        } finally {
            //continua para não travar a fila
            lastUpdateId = id;
        }
    }

    private void pausa(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    //Até o allowed-chat-id ser configurado, nao vai aceitar nada.
    private boolean chatPermitido(JsonNode update) {
        JsonNode msg = update.has("callback_query") ? update.path("callback_query").path("message")
                : update.path("message");
        String chatId = msg.path("chat").path("id").asText();
        return !allowedChatId.isBlank() && allowedChatId.equals(chatId);
    }

    private void handleUpdate(JsonNode update) {
        if (update.has("callback_query")) {
            handleCallback(update.path("callback_query"));
            return;
        }
        JsonNode message = update.path("message");
        if (message.isMissingNode() || !message.has("text")) {
            return;
        }
        String chatId = message.path("chat").path("id").asText();
        String text = message.path("text").asText().trim();
        log.info("Mensagem recebida de {}: {}", chatId, text);

        //Em grupos o comando pode vir como "/add@NomeDoBot"
        //remove o sufixo
        String command = text.split("\\s+")[0].split("@")[0].toLowerCase();

        long userId = message.path("from").path("id").asLong();

        switch (command) {
            case "/start" -> telegramService.sendHtml(chatId, MENSAGEM_START);
            case "/add"   -> handleBusca(chatId, userId, text, false);
            case "/preco" -> handleBusca(chatId, userId, text, true);
            case "/list"  -> handleList(chatId, userId, message.path("from")
                    .path("first_name")
                    .asText(""));
            case "/remove" -> handleRemove(chatId, userId, text);
            default -> { }
        }
    }

    // Trata /add e /preco: busca o jogo e mostra os botões. No /preco, responde direto se o resultado for único.
    private void handleBusca(String chatId, long userId, String text, boolean consultaPreco) {
        String[] partes = text.split("\\s+", 2);
        if (partes.length < 2 || partes[1].isBlank()) {
            String comando = consultaPreco ? "/preco" : "/add";
            telegramService.sendMessage(chatId, "Use: " + comando + " nome do jogo", null);
            return;
        }

        String nome = partes[1].trim();
        List<GameMatch> jogos;
        try {
            jogos = priceCollector.busca(nome);
        } catch (ItadException e) {
            log.warn("ITAD falhou na busca (status {})", e.status());
            telegramService.sendMessage(chatId, FALHA_ITAD, null);
            return;
        }

        if (jogos.isEmpty()) {
            telegramService.sendMessage(chatId, "Não encontrei nenhum jogo com esse nome.", null);
            return;
        }
        if (consultaPreco) {
            List<GameMatch> exatos = jogos.stream().filter(jogo -> jogo.nomeJogo().equalsIgnoreCase(nome)).toList();
            if (jogos.size() == 1 || exatos.size() == 1) {
                GameMatch jogo = exatos.size() == 1 ? exatos.getFirst() : jogos.getFirst();
                telegramService.sendMessage(chatId, consultaPreco(jogo), null);
                return;
            }
        }
        var teclado = consultaPreco ? TecladoEscolhaJogo.montaConsultaPreco(jogos, userId)
                : TecladoEscolhaJogo.monta(jogos, userId);
        long messageId = telegramService.sendMessage(chatId, "Qual destes? (só quem pediu pode escolher)", teclado);
        cacheBuscas.guarda(Long.parseLong(chatId), messageId, jogos);
    }

    // Consulta o preço e o menor histórico de um jogo, sem criar alerta.
    private String consultaPreco(GameMatch jogo) {
        try {
            Offer oferta = buscaOfertas(List.of(jogo.id())).get(jogo.id());
            var historico = buscaHistorico(oferta == null ? List.of() : List.of(jogo.id()));
            return jogo.nomeJogo() + " — " + MensagemPreco.resumo(
                    oferta, historico.orElse(Map.of()).get(jogo.id()), historico.isEmpty());
        } catch (ItadException e) {
            log.warn("ITAD falhou ao consultar preço (status {})", e.status());
            return FALHA_ITAD;
        }
    }

    private Map<String, Offer> buscaOfertas(List<String> ids) {
        return priceCollector.precos(ids).stream()
                .collect(Collectors.toMap(Offer::gameId, Function.identity(), (a, b) -> a));
    }

    // Vazio quando o ITAD falha, para diferenciar "sem histórico" de "histórico indisponível".
    private Optional<Map<String, BigDecimal>> buscaHistorico(List<String> ids) {
        if (ids.isEmpty()) {
            return Optional.of(Map.of());
        }
        try {
            return Optional.of(priceCollector.precoHistorico(ids));
        } catch (ItadException e) {
            log.warn("ITAD falhou ao consultar histórico (status {})", e.status());
            return Optional.empty();
        }
    }

    private void handleList(String chatId, long userId, String firstName) {
        List<GameMatch> jogos;
        try {
            jogos = alertaService.alertasDaPessoa(Long.parseLong(chatId), userId);
        } catch (DataAccessException e) {
            log.error("Falha ao listar alertas ({})", e.getClass().getSimpleName());
            telegramService.sendMessage(chatId, "Não consegui buscar sua lista agora. Tente de novo em instantes.", null);
            return;
        }

        if (jogos.isEmpty()) {
            telegramService.sendMessage(chatId, "Você ainda não acompanha nenhum jogo. Use /add nome do jogo.", null);
            return;
        }

        Map<String, Offer> ofertas = Map.of();
        boolean falhaPrecos = false;
        List<String> ids = jogos.stream().map(GameMatch::id).toList();
        try {
            ofertas = buscaOfertas(ids);
        } catch (ItadException e) {
            log.warn("ITAD falhou ao consultar preços da lista (status {})", e.status());
            falhaPrecos = true;
        }
        var historico = buscaHistorico(ids.stream().filter(ofertas::containsKey).toList());
        Map<String, BigDecimal> minimos = historico.orElse(Map.of());

        String cabecalho = firstName.isBlank() ? "Seus jogos:\n" : "Jogos de " + firstName + ":\n";
        StringBuilder sb = new StringBuilder(cabecalho);
        for (int i = 0; i < jogos.size(); i++) {
            GameMatch jogo = jogos.get(i);
            String resumo = falhaPrecos ? "Preço indisponível agora"
                    : MensagemPreco.resumo(ofertas.get(jogo.id()), minimos.get(jogo.id()), historico.isEmpty());
            String linha = (i + 1) + ". " + jogo.nomeJogo() + " — " + resumo + "\n";
            // Passou do limite: envia o que já foi montado e continua em outra mensagem.
            if (sb.length() + linha.length() > LIMITE_MENSAGEM) {
                telegramService.sendMessage(chatId, sb.toString(), null);
                sb = new StringBuilder(cabecalho);
            }
            sb.append(linha);
        }
        telegramService.sendMessage(chatId, sb.toString(), null);
    }

    private void handleRemove(String chatId, long userId, String text) {
        List<GameMatch> jogos;
        try {
            jogos = alertaService.alertasDaPessoa(Long.parseLong(chatId), userId);
        } catch (DataAccessException e) {
            log.error("Falha ao listar alertas para remover ({})", e.getClass().getSimpleName());
            telegramService.sendMessage(chatId, "Não consegui buscar sua lista agora. Tente de novo em instantes.", null);
            return;
        }
        if (jogos.isEmpty()) {
            telegramService.sendMessage(chatId, "Você não acompanha nenhum jogo.", null);
            return;
        }
        String[] partes = text.split("\\s+", 2);
        if (partes.length == 2 && !partes[1].isBlank()) {
            String filtro = partes[1].trim().toLowerCase();
            jogos = jogos.stream()
                    .filter(j -> j.nomeJogo().toLowerCase().contains(filtro))
                    .toList();
            if (jogos.isEmpty()) {
                telegramService.sendMessage(chatId, "Você não acompanha nenhum jogo com esse nome.", null);
                return;
            }
        }
        telegramService.sendMessage(chatId, "Qual jogo você quer parar de acompanhar? (só quem pediu pode escolher)",
                TecladoEscolhaJogo.montaRemocao(jogos, userId));
    }

    private void handleCallbackBusca(JsonNode cb, String prefixo, String itadId, long userId) {
        String callbackId = cb.path("id").asText();
        JsonNode from = cb.path("from");
        long clickerId = from.path("id").asLong();
        // Só quem fez a busca pode escolher o jogo.
        if (clickerId != userId) {
            telegramService.answerCallbackQuery(callbackId, "Só quem pediu pode escolher.");
            return;
        }

        long chatId = cb.path("message").path("chat").path("id").asLong();
        long messageId = cb.path("message").path("message_id").asLong();
        String chat = String.valueOf(chatId);

        Optional<GameMatch> jogo = cacheBuscas.acha(chatId, messageId, itadId);
        telegramService.answerCallbackQuery(callbackId, null);
        // A busca expira após 10 minutos ou quando o bot reinicia.
        if (jogo.isEmpty()) {
            telegramService.editMessageText(chat, messageId, "Essa busca expirou. Use /" + prefixo + " de novo.");
            return;
        }
        if (prefixo.equals(CallbackPreco.PREFIXO)) {
            telegramService.editMessageText(chat, messageId, consultaPreco(jogo.get()));
            return;
        }

        adicionaAlerta(from, chatId, messageId, clickerId, jogo.get());
    }

    // Grava o alerta e depois confere se o ITAD tem preço da Steam, avisando na mesma mensagem.
    private void adicionaAlerta(JsonNode from, long chatId, long messageId, long clickerId, GameMatch jogo) {
        String chat = String.valueOf(chatId);
        String username = from.hasNonNull("username") ? from.path("username").asText() : null;
        AlertaService.Resultado resultado;
        try {
            resultado = alertaService.adiciona(
                    chatId, clickerId, from.path("first_name").asText(""), username, jogo);
        }catch (DataAccessException e) {
            log.error("Falha ao gravar alerta ({})", e.getClass().getSimpleName());
            telegramService.editMessageText(chat, messageId, "Não consegui salvar agora. Use /add de novo.");
            return;
        }

        String titulo = jogo.nomeJogo();
        String texto = resultado == AlertaService.Resultado.ADICIONADO
                ? "Acompanhando: " + titulo
                : "Você já acompanha: " + titulo;
        try {
            if (!buscaOfertas(List.of(jogo.id())).containsKey(jogo.id())) {
                texto += "\nO IsThereAnyDeal não retornou um preço da Steam para este item."
                        + " Os alertas dependem de um preço disponível.";
            }
        } catch (ItadException e) {
            log.warn("ITAD falhou ao conferir preço no /add (status {})", e.status());
            texto += "\nNão consegui conferir o preço agora.";
        }
        telegramService.editMessageText(chat, messageId, texto);
    }

    private void handleCallbackRemove(JsonNode cb) {
        String callbackId = cb.path("id").asText();

        Optional<CallbackRemove> parsed = CallbackRemove.parse(cb.path("data").asText());
        if (parsed.isEmpty()) {
            telegramService.answerCallbackQuery(callbackId, null);
            return;
        }
        CallbackRemove rem = parsed.get();

        long clickerId = cb.path("from").path("id").asLong();
        if (clickerId != rem.userId()) {
            telegramService.answerCallbackQuery(callbackId, "Só quem pediu pode escolher.");
            return;
        }
        telegramService.answerCallbackQuery(callbackId, null);

        long chatId = cb.path("message").path("chat").path("id").asLong();
        long messageId = cb.path("message").path("message_id").asLong();
        String chat = String.valueOf(chatId);

        Optional<String> titulo;
        boolean removido;
        try {
            titulo = alertaService.tituloDoJogo(rem.itadId());
            removido = alertaService.remove(chatId, clickerId, rem.itadId());
        } catch (DataAccessException e) {
            log.error("Falha ao remover alerta ({})", e.getClass().getSimpleName());
            telegramService.editMessageText(chat, messageId, "Não consegui remover agora. Use /remove de novo.");
            return;
        }

        String nome = titulo.orElse("esse jogo");
        String texto = removido
                ? "Deixei de acompanhar " + nome + "."
                : "Você já não acompanhava " + nome + ".";
        telegramService.editMessageText(chat, messageId, texto);
    }

    private void handleCallbackCancelar(JsonNode cb) {
        String callbackId = cb.path("id").asText();
        Optional<CallbackCancelar> parsed = CallbackCancelar.parse(cb.path("data").asText());
        if (parsed.isEmpty()) {
            telegramService.answerCallbackQuery(callbackId, null);
            return;
        }
        if (cb.path("from").path("id").asLong() != parsed.get().userId()) {
            telegramService.answerCallbackQuery(callbackId, "Só quem pediu pode cancelar.");
            return;
        }
        telegramService.answerCallbackQuery(callbackId, null);
        long chatId = cb.path("message").path("chat").path("id").asLong();
        long messageId = cb.path("message").path("message_id").asLong();
        cacheBuscas.remove(chatId, messageId);
        telegramService.editMessageText(String.valueOf(chatId), messageId, "Cancelado.");
    }

    // O prefixo do callback_data define a ação e o tipo usado para ler a escolha.
    private void handleCallback(JsonNode cb) {
        String data = cb.path("data").asText("");
        String prefixo = data.split(":", 2)[0];
        switch (prefixo) {
            case CallbackAdd.PREFIXO -> CallbackAdd.parse(data).ifPresentOrElse(
                    add -> handleCallbackBusca(cb, prefixo, add.itadId(), add.userId()),
                    () -> telegramService.answerCallbackQuery(cb.path("id").asText(), null));
            case CallbackPreco.PREFIXO -> CallbackPreco.parse(data).ifPresentOrElse(
                    preco -> handleCallbackBusca(cb, prefixo, preco.itadId(), preco.userId()),
                    () -> telegramService.answerCallbackQuery(cb.path("id").asText(), null));
            case CallbackRemove.PREFIXO -> handleCallbackRemove(cb);
            case CallbackCancelar.PREFIXO -> handleCallbackCancelar(cb);
            default -> telegramService.answerCallbackQuery(cb.path("id").asText(), null);
        }
    }
}
