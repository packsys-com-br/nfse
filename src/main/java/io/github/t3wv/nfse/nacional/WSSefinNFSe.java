package io.github.t3wv.nfse.nacional;

import io.github.t3wv.nfse.NFSeConfig;
import io.github.t3wv.nfse.NFSeLogger;
import io.github.t3wv.nfse.nacional.classes.nfsenacional.*;
import io.github.t3wv.nfse.utils.*;
import org.apache.commons.lang3.ObjectUtils;
import org.apache.commons.lang3.StringUtils;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.stream.StreamSource;
import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.AbstractMap;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.zip.GZIPOutputStream;

public class WSSefinNFSe implements NFSeLogger {

    /** XSD da DPS validado antes do envio: leiaute 1.02 (NT SE/CGNFS-e 009), pacote oficial de 08/12/2026 */
    public static final String XSD_DPS = "NFSeNacional_nfse-esquemas_xsd-v1-02-20261208/DPS_v1.02.xsd";

    /**
     * Produção, ambiente 2 da Sefin Nacional: aceita só documentos no leiaute 1.02 (NT 009), que é o leiaute que esta
     * biblioteca gera. Em operação desde 08/12/2026, em paralelo ao ambiente 1. O swagger (/v2/swagger/docs/v1) tem os
     * mesmos caminhos do ambiente 1 (/nfse, /nfse/{chave}/eventos, /dps/{id}), só com a base /v2.
     */
    public static final String URL_BASE_PRODUCAO = "https://sefin.nfse.gov.br/v2";
    /**
     * Produção, ambiente 1 da Sefin Nacional: leiaute 1.01 (NT 004 + NT 007), mantido durante a transição para o 1.02.
     * Não aceita a DPS gerada por esta biblioteca. Eventos de NFS-e emitidas no 1.01 podem precisar deste endpoint
     * (o ambiente 2 "apoia exclusivamente documentos na versão 1.02"); o swagger não esclarece.
     * <p>
     * Limitação: nenhum método desta classe usa este endpoint. Consultas, eventos e cancelamentos em produção vão
     * sempre para {@link #URL_BASE_PRODUCAO} (/v2), com pedido de evento na versão 1.02, inclusive para NFS-e emitidas
     * no 1.01. Se o ambiente 2 recusar uma dessas notas, o evento precisa ser enviado ao ambiente 1 por fora.
     */
    public static final String URL_BASE_PRODUCAO_LEIAUTE_101 = "https://sefin.nfse.gov.br/sefinnacional";
    /**
     * Produção restrita (homologação): endpoint único, sem ambiente 2 (/v2 responde 404); a release 3 da NT 009 está
     * nele desde 07/12/2026.
     */
    public static final String URL_BASE_HOMOLOGACAO = "https://sefin.producaorestrita.nfse.gov.br/sefinnacional";
    private static final String URL_PRODUCAO_NFSE = URL_BASE_PRODUCAO + "/nfse";
    private static final String URL_HOMOLOGACAO_NFSE = URL_BASE_HOMOLOGACAO + "/nfse";

    private final NFSeObjectMapper objectMapper = new NFSeObjectMapper();
    private final NFSeConfig config;

    public WSSefinNFSe(final NFSeConfig config) {
        this.config = config;
    }

    /**
     * Busca uma NFS-e (Nota Fiscal de Serviços Eletrônica) pelo número de chave de acesso.
     *
     * <p>A chave de acesso é normalizada antes da consulta por
     * {@link NFSeUtils#normalizarChaveAcessoNFSe(String)}: saem separadores e o prefixo {@code NFS}
     * ou {@code NFSe}, e a chave precisa ter exatamente 50 letras ou dígitos.
     * A requisição é direcionada ao ambiente de homologação ou produção conforme a configuração
     * definida em {@code config.isTeste()}.
     *
     * <p>Os possíveis retornos são:
     * <ul>
     *   <li>{@code 200 OK} – Consulta realizada com sucesso. O valor do par será uma instância
     *       de {@link NFSeSefinNacionalGetResponse} contendo os dados da NFS-e.</li>
     *   <li>{@code 400 Bad Request} – Requisição inválida.</li>
     *   <li>{@code 401 Unauthorized} – Não autorizado.</li>
     *   <li>{@code 403 Forbidden} – Acesso proibido.</li>
     *   <li>{@code 404 Not Found} – NFS-e não encontrada.</li>
     *       Para os casos 400, 401, 403 e 404, o valor do par será uma instância de
     *       {@link NFSeSefinNacionalResponseErro} contendo os detalhes do erro retornado pela API.
     * </ul>
     *
     * @param chaveAcesso chave de acesso da NFS-e, podendo conter separadores, que são removidos
     *                    antes da validação e da consulta; após a normalização, deve conter
     *                    exatamente 50 letras ou dígitos
     * @return um {@link Map.Entry} onde a chave é o código de status HTTP da resposta
     *         ({@link java.net.HttpURLConnection#HTTP_OK} para sucesso, ou o código de erro
     *         correspondente) e o valor é o objeto deserializado da resposta
     *         ({@link NFSeSefinNacionalGetResponse} ou {@link NFSeSefinNacionalResponseErro})
     * @throws IllegalArgumentException se a chave de acesso normalizada não contiver
     *                                  exatamente 50 letras ou dígitos
     * @throws IllegalStateException    se a API retornar um código de status HTTP não tratado
     * @throws Exception                se ocorrer qualquer erro de I/O, URI inválida ou falha
     *                                  na desserialização da resposta
     */
    public Map.Entry<Integer, Object> buscarNFSeByChaveAcesso(final String chaveAcesso) throws Exception {
        //normaliza e valida a chave: 50 letras ou dígitos (CNPJ alfanumérico e release 3 da NT 009)
        final String chaveAcessoNormalizada = NFSeUtils.normalizarChaveAcessoNFSe(chaveAcesso);

        //busca os dados
        final URI url = new URI(String.format("%s/%s", config.isTeste() ? URL_HOMOLOGACAO_NFSE : URL_PRODUCAO_NFSE, chaveAcessoNormalizada));
        final NFSeHttpResponse<String> response = new NFSeHttpClient(config).sendGetRequest(url);
        this.getLogger().info("Response status code: {}", response.statusCode());
        this.getLogger().debug("Response status code: {} - {}", response.statusCode(), response.body());
        switch (response.statusCode()) {
            case HttpURLConnection.HTTP_OK:
                return new AbstractMap.SimpleEntry<>(HttpURLConnection.HTTP_OK, this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalGetResponse.class));
            case HttpURLConnection.HTTP_BAD_REQUEST:
            case HttpURLConnection.HTTP_UNAUTHORIZED:
            case HttpURLConnection.HTTP_FORBIDDEN:
            case HttpURLConnection.HTTP_NOT_FOUND:
                return new AbstractMap.SimpleEntry<>(response.statusCode(), this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalResponseErro.class));
            default:
                throw new IllegalStateException(String.format("Consulta de NFSe '%s' retornou erro '%d'!", chaveAcessoNormalizada, response.statusCode()));
        }
    }

    /**
     * Consulta NFSe XML pela chave de acesso
     *
     * @param nfseChaveAcesso chave de acesso da nfse
     * @return XML da NFSe
     * @throws IllegalArgumentException se a chave não tiver 50 letras ou dígitos, depois de normalizada
     * @throws Exception Caso erro.
     */
    public String buscarNFSeXmlByChaveAcesso(final String nfseChaveAcesso) throws Exception {
        final String chaveAcessoNormalizada = NFSeUtils.normalizarChaveAcessoNFSe(nfseChaveAcesso);
        final Map.Entry<Integer, Object> response = this.buscarNFSeByChaveAcesso(chaveAcessoNormalizada);
        if (response.getKey().equals(HttpURLConnection.HTTP_OK)) {
            final NFSeSefinNacionalGetResponse nfse = (NFSeSefinNacionalGetResponse) response.getValue();
            return NFSeUtils.decodeXmlGZipB64(nfse.getNfseXmlGZipB64());
        } else {
            final NFSeSefinNacionalResponseErro erro = (NFSeSefinNacionalResponseErro) response.getValue();
            throw new Exception(String.format("Não foi possível obter o xml da nota fiscal via chave de acesso '%s': [HTTP response code %s] - %s", chaveAcessoNormalizada, response.getKey(), erro.getErro().stream().map(e -> String.format("%s - %s;", e.getCodigo(), e.getDescricao())).collect(Collectors.joining())));
        }
    }

    /**
     * Emite uma NFSe a partir de um DPS
     *
     * @param dps Objeto DPS.
     * @return Objeto de resposta da emissão.
     * @throws Exception Caso erro.
     */
    public Map.Entry<Integer, Object> emitirNFSeByDPS(final NFSeSefinNacionalDPS dps) throws Exception {
        //gera os defaults
        if (dps.getInfDPS().getTipoAmbiente() == null) {
            dps.getInfDPS().setTipoAmbiente(this.config.isTeste() ? NFSeSefinNacionalTipoAmbiente.HOMOLOGACAO : NFSeSefinNacionalTipoAmbiente.PRODUCAO);
        }
        if (dps.getInfDPS().getDataHoraEmissao() == null) {
            dps.getInfDPS().setDataHoraEmissao(ZonedDateTime.of(LocalDateTime.now(), ZoneId.of("-03:00")));
        }
        if (dps.getInfDPS().getTipoEmitente() == null) {
            dps.getInfDPS().setTipoEmitente(NFSeSefinNacionalInfDPSTipoEmitente.PRESTADOR);
        }
        if (StringUtils.isBlank(dps.getInfDPS().getVersaoApp())) {
            dps.getInfDPS().setVersaoApp(String.format("T3W %s", dps.getInfDPS().getTipoAmbiente().getDescricao()));
        }
        if (dps.getInfDPS().getDataInicioPrestacaoServico() == null) {
            dps.getInfDPS().setDataInicioPrestacaoServico(LocalDate.now());
        }

        //valida o ambiente
        final boolean dpsHomologacao = NFSeSefinNacionalTipoAmbiente.HOMOLOGACAO.equals(dps.getInfDPS().getTipoAmbiente());
        final boolean sistemaHomologacao = this.config.isTeste();
        if (dpsHomologacao != sistemaHomologacao) {
            throw new IllegalStateException(String.format("O ambiente do DPS (%s) não corresponde ao ambiente do sistema (%s)!", dpsHomologacao ? "HOMOLOGAÇÃO" : "PRODUÇÃO", sistemaHomologacao ? "HOMOLOGAÇÃO" : "PRODUÇÃO"));
        }

        // Gera o id e seta no objeto para preenchimento no xml
        dps.getInfDPS().setId(NFSeUtils.gerarDPSId(dps));


        //cria os validatores
        final NFSeXmlValidator xmlValidator = new NFSeXmlValidator(new StreamSource(WSSefinNFSe.class.getClassLoader().getResource(XSD_DPS).toURI().toString()));

        //gera o xml e valida
        final String xmlNaoAssinado = dps.toXml();
        getLogger().debug(xmlNaoAssinado);
        final List<String> xmlNaoAssinadoErros = xmlValidator.validateAndGetErrors(xmlNaoAssinado).getLeft();
        assert xmlNaoAssinadoErros.isEmpty() : String.format("XML não assinado do DPS não é válido: %s", String.join("; ", xmlNaoAssinadoErros));

        //assina o xml e revalida
        final String xmlAssinado = new NFSeAssinaturaDigital(this.config)
            .setOmitirDeclaracaoXML(false)
            .setUsarIdComoReferencia(false)
            .assinarDocumento(xmlNaoAssinado);
        getLogger().debug(xmlAssinado);
        final List<String> xmlAssinadoErros = xmlValidator.validateAndGetErrors(xmlNaoAssinado).getLeft();
        assert xmlAssinadoErros.isEmpty() : String.format("XML assinado do DPS não é válido: %s", String.join("; ", xmlAssinadoErros));

        byte[] gzipped;
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); GZIPOutputStream gos = new GZIPOutputStream(baos)) {
            gos.write(xmlAssinado.getBytes(StandardCharsets.UTF_8));
            gos.finish();
            gzipped = baos.toByteArray();
        }

        final URI uri = new URI(String.format("%s", config.isTeste() ? URL_HOMOLOGACAO_NFSE : URL_PRODUCAO_NFSE));
        final String body = String.format("{dpsXmlGZipB64:\"%s\"}", Base64.getEncoder().encodeToString(gzipped));
        final NFSeHttpResponse<String> response = new NFSeHttpClient(config).sendPostRequest(uri, body);
        this.getLogger().info("Response emissão by DPS status code: {}", response.statusCode());
        this.getLogger().debug("Response emissão by DPS status code: {} - {}", response.statusCode(), response.body());
        switch (response.statusCode()) {
            case HttpURLConnection.HTTP_CREATED:
                return new AbstractMap.SimpleEntry<>(HttpURLConnection.HTTP_CREATED, this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalNFSePostResponseSucesso.class));
            case HttpURLConnection.HTTP_BAD_REQUEST:
            case HttpURLConnection.HTTP_UNAUTHORIZED:
            case HttpURLConnection.HTTP_FORBIDDEN:
            case HttpURLConnection.HTTP_NOT_FOUND:
                try {
                    return new AbstractMap.SimpleEntry<>(HttpURLConnection.HTTP_BAD_REQUEST, this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalNFSePostResponseErro.class));
                } catch (Exception e) {
                    throw new ParserConfigurationException(String.format("Envio de DPS para emissão de NFSe retornou código '%d' com body não parseável: %s", response.statusCode(), response.body()));
                }
            default:
                throw new IllegalStateException(String.format("Envio de DPS para emissão de NFSe retornou código de erro não previsto '%d': %s!", response.statusCode(), response.body()));
        }
    }

    /**
     * Emite um evento de cancelamento para uma NFSe
     *
     * <p>A chave de acesso do pedido é normalizada por
     * {@link NFSeUtils#normalizarChaveAcessoNFSe(String)} e gravada de volta no objeto recebido,
     * antes de qualquer outro preenchimento.
     *
     * @throws IllegalArgumentException se a chave do pedido não for válida, antes de qualquer envio
     */
    public Map.Entry<Integer, Object> enviarPedidoRegistroEvento(final NFSeSefinNacionalPedRegEvt pedidoRegistroEvento) throws Exception {
        //normaliza a chave antes de tudo: ela vai no XML, no id e na URL
        pedidoRegistroEvento.getInfPedReg().setChaveAcessoNFSE(NFSeUtils.normalizarChaveAcessoNFSe(pedidoRegistroEvento.getInfPedReg().getChaveAcessoNFSE()));

        //gera os defaults
        if (pedidoRegistroEvento.getInfPedReg().getTpAmb() == null) {
            pedidoRegistroEvento.getInfPedReg().setTpAmb(this.config.isTeste() ? NFSeSefinNacionalTipoAmbiente.HOMOLOGACAO : NFSeSefinNacionalTipoAmbiente.PRODUCAO);
        }
        if (pedidoRegistroEvento.getInfPedReg().getDhEvento() == null) {
            pedidoRegistroEvento.getInfPedReg().setDhEvento(ZonedDateTime.of(LocalDateTime.now(), ZoneId.of("-03:00")));
        }
        if (StringUtils.isBlank(pedidoRegistroEvento.getInfPedReg().getVerAplic())) {
            pedidoRegistroEvento.getInfPedReg().setVerAplic(String.format("T3W %s", pedidoRegistroEvento.getInfPedReg().getTpAmb().getDescricao()));
        }
        if (pedidoRegistroEvento.getInfPedReg().getEvento() == null) {
            pedidoRegistroEvento.getInfPedReg().setEvento(new NFSeSefinNacionalInfPedRegTE101101()
                .setcMotivo(NFSeSefinNacionalTSCodJustCanc.OUTROS)
                .setxMotivo("Motivo não especificado"));
        }

        //valida o ambiente
        final boolean solicitacaoHomologacao = NFSeSefinNacionalTipoAmbiente.HOMOLOGACAO.equals(pedidoRegistroEvento.getInfPedReg().getTpAmb());
        final boolean sistemaHomologacao = this.config.isTeste();
        if (solicitacaoHomologacao != sistemaHomologacao) {
            throw new IllegalStateException(String.format("O ambiente do evento (%s) não corresponde ao ambiente do sistema (%s)!", solicitacaoHomologacao ? "HOMOLOGAÇÃO" : "PRODUÇÃO", sistemaHomologacao ? "HOMOLOGAÇÃO" : "PRODUÇÃO"));
        }

        // Gera o id e seta no objeto para preenchimento no xml
        pedidoRegistroEvento.getInfPedReg().setId(NFSeUtils.gerarEventoId(pedidoRegistroEvento));

        final String body;
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream(); GZIPOutputStream gos = new GZIPOutputStream(baos)) {
            gos.write(new NFSeAssinaturaDigital(this.config).setOmitirDeclaracaoXML(false).setUsarIdComoReferencia(false).assinarDocumento(pedidoRegistroEvento.toXml(), "infPedReg").getBytes(StandardCharsets.UTF_8));
            gos.finish();
            body = String.format("{pedidoRegistroEventoXmlGZipB64:\"%s\"}", Base64.getEncoder().encodeToString(baos.toByteArray()));
        }

        final URI uri = new URI(String.format("%s/%s/eventos", config.isTeste() ? URL_HOMOLOGACAO_NFSE : URL_PRODUCAO_NFSE, pedidoRegistroEvento.getInfPedReg().getChaveAcessoNFSE()));
        final NFSeHttpResponse<String> response = new NFSeHttpClient(config).sendPostRequest(uri, body);
        switch (response.statusCode()) {
            case HttpURLConnection.HTTP_CREATED:
                return new AbstractMap.SimpleEntry<>(HttpURLConnection.HTTP_CREATED, this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalEventosPostResponseSucesso.class));
            case HttpURLConnection.HTTP_BAD_REQUEST:
                return new AbstractMap.SimpleEntry<>(HttpURLConnection.HTTP_BAD_REQUEST, this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalResponseErro.class));
            default:
                throw new IllegalStateException(String.format("Erro ao enviar DPS: %s", this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalResponseErro.class).getErro()));
        }
    }

    /**
     * Solicita os eventos de uma NFSe pela chave de acesso.
     *
     * @param chave Chave de acesso da nfse.
     * @param codigoEvento Codigo do evento
     * @param seq Sequencial do evento
     * @return Eventos da NFSe.
     * @throws IllegalArgumentException se a chave não tiver 50 letras ou dígitos, depois de normalizada
     * @throws Exception Caso erro.
     */
    public Map.Entry<Integer, Object> solicitarEventos(final String chave, final String codigoEvento, final Integer seq) throws Exception {
        final URI uri = new URI(String.format("%s/%s/eventos/%s/%s", config.isTeste() ? URL_HOMOLOGACAO_NFSE : URL_PRODUCAO_NFSE, NFSeUtils.normalizarChaveAcessoNFSe(chave), ObjectUtils.firstNonNull(codigoEvento, "="), ObjectUtils.firstNonNull(seq, "=")));
        final NFSeHttpResponse<String> response = new NFSeHttpClient(config).sendGetRequest(uri);
        switch (response.statusCode()) {
            case HttpURLConnection.HTTP_OK:
                return new AbstractMap.SimpleEntry<>(HttpURLConnection.HTTP_OK, this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalEventosPostResponseSucesso.class));
            case HttpURLConnection.HTTP_BAD_REQUEST:
                return new AbstractMap.SimpleEntry<>(HttpURLConnection.HTTP_BAD_REQUEST, this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalResponseErro.class));
            default:
                throw new IllegalStateException(String.format("Erro ao enviar DPS: %s", this.objectMapper.convertValue(this.objectMapper.readTree(response.body()), NFSeSefinNacionalResponseErro.class).getErro()));
        }
    }
}
