package io.github.t3wv.nfse.nacional.danfse;

import org.apache.commons.lang3.StringUtils;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Formatações de texto do DANFSe (documentos, CEP, telefone, códigos, valores e datas), conforme a tabela do item 2.4.5 da
 * NT 008. Os métodos aceitam null; os campos sem informação no XML saem com um traço (nota 12).
 */
final class DanfseFormatador {

    /** Conteúdo dos campos sem informação no XML (item 2.4.5, nota 12). */
    static final String SEM_INFORMACAO = "-";

    private static final DateTimeFormatter DATA = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter DATA_HORA = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss");
    private static final Locale PT_BR = Locale.forLanguageTag("pt-BR");
    /**
     * DDD seguido de telefone de 8 dígitos começando de 2 a 9 (fixo, ou celular no formato antigo, sem o nono dígito) ou de
     * celular com 9 dígitos começando com 9.
     */
    private static final String TELEFONE_BRASILEIRO = "[1-9]{2}([2-9]\\d{7}|9\\d{8})";

    /** Sigla da UF pelos dois primeiros dígitos do código de município do IBGE. */
    private static final Map<String, String> UF_POR_CODIGO_IBGE = criarUfPorCodigoIbge();

    private static Map<String, String> criarUfPorCodigoIbge() {
        final Map<String, String> mapa = new HashMap<>();
        mapa.put("11", "RO");
        mapa.put("12", "AC");
        mapa.put("13", "AM");
        mapa.put("14", "RR");
        mapa.put("15", "PA");
        mapa.put("16", "AP");
        mapa.put("17", "TO");
        mapa.put("21", "MA");
        mapa.put("22", "PI");
        mapa.put("23", "CE");
        mapa.put("24", "RN");
        mapa.put("25", "PB");
        mapa.put("26", "PE");
        mapa.put("27", "AL");
        mapa.put("28", "SE");
        mapa.put("29", "BA");
        mapa.put("31", "MG");
        mapa.put("32", "ES");
        mapa.put("33", "RJ");
        mapa.put("35", "SP");
        mapa.put("41", "PR");
        mapa.put("42", "SC");
        mapa.put("43", "RS");
        mapa.put("50", "MS");
        mapa.put("51", "MT");
        mapa.put("52", "GO");
        mapa.put("53", "DF");
        return Collections.unmodifiableMap(mapa);
    }

    /**
     * Classe utilitária, não deve ser instanciada.
     */
    private DanfseFormatador() {
    }

    /**
     * Normaliza o texto do XML: troca caracteres de controle e sequências de espaços (inclusive as quebras de linha da
     * indentação do XML) por um único espaço, como faz o DANFSe gerado pelo Sistema Nacional.
     *
     * @param texto texto do XML, ou null
     * @return texto normalizado, ou string vazia
     */
    static String texto(final String texto) {
        if (texto == null) {
            return "";
        }
        final StringBuilder resultado = new StringBuilder();
        texto.codePoints().forEach(codigo -> resultado.appendCodePoint(Character.isISOControl(codigo) || Character.isWhitespace(codigo) ? ' ' : codigo));
        return resultado.toString().replaceAll(" {2,}", " ").trim();
    }

    /**
     * Normaliza o texto do XML como {@link #texto(String)}, mas linha a linha, mantendo as quebras de linha (\n, \r\n ou \r)
     * como \n. Linhas em branco no início e no fim são removidas.
     *
     * @param texto texto do XML, ou null
     * @return texto normalizado, ou string vazia
     */
    static String textoComQuebras(final String texto) {
        if (texto == null) {
            return "";
        }
        return StringUtils.strip(Arrays.stream(texto.split("\r\n|\r|\n", -1)).map(DanfseFormatador::texto).collect(Collectors.joining("\n")));
    }

    /**
     * @param texto texto já formatado, ou null
     * @return o texto, ou um traço quando vazio (nota 12)
     */
    static String ouTraco(final String texto) {
        final String normalizado = texto(texto);
        return normalizado.isEmpty() ? SEM_INFORMACAO : normalizado;
    }

    /**
     * Limita o texto à quantidade de caracteres do campo, terminando com reticências quando passar (item 2.4.5).
     *
     * @param texto texto a limitar, ou null
     * @param maximo quantidade máxima de caracteres, já contando as reticências
     * @return o texto inteiro, se couber, ou os primeiros {@code maximo - 3} caracteres seguidos de reticências
     */
    static String limitar(final String texto, final int maximo) {
        return cortar(texto(texto), maximo);
    }

    /**
     * Como {@link #limitar(String, int)}, para um texto já normalizado.
     *
     * @param normalizado texto já normalizado
     * @param maximo quantidade máxima de caracteres, já contando as reticências
     * @return o texto inteiro, se couber, ou os primeiros {@code maximo - 3} caracteres seguidos de reticências
     */
    static String cortar(final String normalizado, final int maximo) {
        if (normalizado.length() <= maximo) {
            return normalizado;
        }
        return semSeparadorNoFim(normalizado.substring(0, maximo - DanfseCanvas.RETICENCIAS.length())) + DanfseCanvas.RETICENCIAS;
    }

    /**
     * @param texto texto cortado
     * @return o texto sem espaços, pontuação e pipes no fim, para as reticências não virem depois de um separador
     */
    static String semSeparadorNoFim(final String texto) {
        return texto.replaceAll("[\\s,;:.|]+$", "");
    }

    /**
     * Junta as partes não vazias com o separador.
     *
     * @param separador separador entre as partes
     * @param partes textos, que podem ser null ou vazios
     * @return texto unido, ou string vazia se nenhuma parte tiver conteúdo
     */
    static String juntar(final String separador, final String... partes) {
        return Arrays.stream(partes).map(DanfseFormatador::texto).filter(parte -> !parte.isEmpty()).collect(Collectors.joining(separador));
    }

    /**
     * Formata CNPJ (nn.nnn.nnn/nnnn-nn, inclusive o alfanumérico) ou CPF (nnn.nnn.nnn-nn); outro valor é devolvido como está.
     *
     * @param valor somente dígitos (ou letras e dígitos no CNPJ alfanumérico)
     * @return documento formatado
     */
    static String cnpjOuCpf(final String valor) {
        final String documento = texto(valor);
        if (documento.matches("[0-9A-Z]{12}\\d{2}")) {
            return documento.replaceAll("(.{2})(.{3})(.{3})(.{4})(.{2})", "$1.$2.$3/$4-$5");
        }
        if (documento.matches("\\d{11}")) {
            return documento.replaceAll("(\\d{3})(\\d{3})(\\d{3})(\\d{2})", "$1.$2.$3-$4");
        }
        return documento;
    }

    /**
     * Formata o documento do participante (CNPJ, CPF ou NIF), identificando o tipo pelo próprio valor: o CNPJ (inclusive o
     * alfanumérico) e o CPF com dígitos verificadores válidos recebem a máscara; qualquer outro valor, como o NIF de um
     * participante do exterior, sai como informado. Validar os dígitos evita mascarar como CPF ou CNPJ um NIF que tenha o mesmo
     * comprimento.
     *
     * @param valor documento informado na NFS-e, ou null
     * @return documento formatado (até 40 caracteres), ou um traço
     */
    static String documento(final String valor) {
        final String documento = texto(valor);
        if (cnpjValido(documento) || cpfValido(documento)) {
            return cnpjOuCpf(documento);
        }
        return ouTraco(limitar(documento, 40));
    }

    private static boolean cnpjValido(final String valor) {
        if (!valor.matches("[0-9A-Z]{12}\\d{2}") || valor.chars().distinct().count() == 1) {
            return false;
        }
        final int primeiro = digitoVerificador(valor.substring(0, 12), 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2);
        final int segundo = digitoVerificador(valor.substring(0, 12) + primeiro, 6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2);
        return valor.endsWith("" + primeiro + segundo);
    }

    private static boolean cpfValido(final String valor) {
        if (!valor.matches("\\d{11}") || valor.chars().distinct().count() == 1) {
            return false;
        }
        final int primeiro = digitoVerificador(valor.substring(0, 9), 10, 9, 8, 7, 6, 5, 4, 3, 2);
        final int segundo = digitoVerificador(valor.substring(0, 9) + primeiro, 11, 10, 9, 8, 7, 6, 5, 4, 3, 2);
        return valor.endsWith("" + primeiro + segundo);
    }

    /**
     * Dígito verificador em módulo 11. Cada caractere vale o seu código menos o do "0", como define a Receita Federal para o
     * CNPJ alfanumérico; nos dígitos, isso é o próprio algarismo.
     */
    private static int digitoVerificador(final String base, final int... pesos) {
        int soma = 0;
        for (int i = 0; i < pesos.length; i++) {
            soma += (base.charAt(i) - '0') * pesos[i];
        }
        final int resto = soma % 11;
        return resto < 2 ? 0 : 11 - resto;
    }

    /**
     * Formata o CEP como nn.nnn-nnn, como no exemplo da tabela do item 2.4.5; outro valor é devolvido como está.
     *
     * @param cep somente dígitos
     * @return CEP formatado
     */
    static String cep(final String cep) {
        final String valor = texto(cep);
        return valor.matches("\\d{8}") ? valor.replaceAll("(\\d{2})(\\d{3})(\\d{3})", "$1.$2-$3") : valor;
    }

    /**
     * Formata o telefone brasileiro com DDD, (nn) nnnn-nnnn (fixo ou celular sem o nono dígito) ou (nn) 9nnnn-nnnn (celular),
     * sem o 55 do país quando vier junto; outro valor (como o telefone do exterior) é devolvido como está.
     *
     * @param telefone somente dígitos
     * @return telefone formatado, ou um traço
     */
    static String telefone(final String telefone) {
        final String valor = texto(telefone);
        final String numero = valor.matches("55" + TELEFONE_BRASILEIRO) ? valor.substring(2) : valor;
        return ouTraco(numero.matches(TELEFONE_BRASILEIRO) ? numero.replaceAll("(\\d{2})(\\d{4,5})(\\d{4})", "($1) $2-$3") : limitar(valor, 20));
    }

    /**
     * Formata o código de tributação nacional (item, subitem e desdobro) como nn.nn.nn.
     *
     * @param codigo código com 6 dígitos
     * @return código formatado
     */
    static String codigoTributacaoNacional(final String codigo) {
        final String valor = texto(codigo);
        return valor.matches("\\d{6}") ? valor.replaceAll("(\\d{2})(\\d{2})(\\d{2})", "$1.$2.$3") : valor;
    }

    /**
     * Formata o código da NBS como n.nnnn.nn.nn.
     *
     * @param codigo código com 9 dígitos
     * @return código formatado, ou um traço
     */
    static String nbs(final String codigo) {
        final String valor = texto(codigo);
        return ouTraco(valor.matches("\\d{9}") ? valor.replaceAll("(\\d)(\\d{4})(\\d{2})(\\d{2})", "$1.$2.$3.$4") : valor);
    }

    /**
     * @param codigoMunicipio código do município do IBGE, com 7 dígitos
     * @return sigla da UF, ou string vazia se o código não for de um município brasileiro
     */
    static String uf(final String codigoMunicipio) {
        final String codigo = texto(codigoMunicipio);
        return codigo.matches("\\d{7}") ? UF_POR_CODIGO_IBGE.getOrDefault(codigo.substring(0, 2), "") : "";
    }

    /**
     * @param id identificador da NFS-e ("NFS" seguido da chave de acesso)
     * @return chave de acesso com 50 posições, sem o prefixo "NFS" (item 2.4.5)
     */
    static String chaveAcesso(final String id) {
        final String valor = texto(id);
        return valor.startsWith("NFS") ? valor.substring(3) : valor;
    }

    /**
     * Formata o valor monetário como "R$ 1.234,56", como no modelo do Anexo I.
     *
     * @param valor valor, ou null
     * @return valor formatado, ou um traço
     */
    static String valor(final BigDecimal valor) {
        return valor == null ? SEM_INFORMACAO : "R$ " + numero(valor);
    }

    /**
     * Formata a alíquota como "5,00 %", como no modelo do Anexo I.
     *
     * @param percentual percentual, ou null
     * @return percentual formatado, ou um traço
     */
    static String percentual(final BigDecimal percentual) {
        return percentual == null ? SEM_INFORMACAO : numero(percentual) + " %";
    }

    private static String numero(final BigDecimal valor) {
        final DecimalFormat formato = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(PT_BR));
        return formato.format(valor.setScale(Math.max(2, valor.scale()), RoundingMode.HALF_EVEN));
    }

    /**
     * @param data data, ou null
     * @return data como DD/MM/AAAA, ou um traço
     */
    static String data(final LocalDate data) {
        return data == null ? SEM_INFORMACAO : DATA.format(data);
    }

    /**
     * @param dataHora data e hora, ou null
     * @return data e hora como DD/MM/AAAA hh:mm:ss, no fuso informado no XML, ou um traço
     */
    static String dataHora(final ZonedDateTime dataHora) {
        return dataHora == null ? SEM_INFORMACAO : DATA_HORA.format(dataHora);
    }

    /**
     * @param texto texto, ou null
     * @return o texto com a primeira letra maiúscula (o leiaute descreve o emitente intermediário em minúsculas)
     */
    static String primeiraMaiuscula(final String texto) {
        final String valor = texto(texto);
        return valor.isEmpty() ? valor : valor.substring(0, 1).toUpperCase(PT_BR) + valor.substring(1);
    }
}
