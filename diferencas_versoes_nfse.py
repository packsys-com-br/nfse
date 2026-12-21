#!/usr/bin/env python3
"""Compara duas versões publicadas da biblioteca (tags vX.Y.Z do upstream).

Chamado pelo aplicar_patches_git_nfse.sh (show_diferencas_versoes), na raiz do fork, com:
  --par DE PARA ROTULO   tags a comparar (ex.: v1.0.61 v1.0.68 "branch anterior ..."); repetível
  --json SAIDA           grava os dados estruturados para o relatório HTML (opcional)

Para cada par, mostra no terminal (e grava no JSON):
  - commits e Pull Requests que entraram entre as duas versões, por área (NFS-e Nacional, DANFSe,
    municípios, schemas, dependências...);
  - Notas Técnicas citadas nas mensagens desses commits: nova na biblioteca, atualizada
    (versão anterior substituída pela nova) ou só ajustes na mesma versão;
  - pacotes de schemas (XSD): o usado na validação da DPS (WSSefinNFSe) e o mais novo de cada
    município incluído na biblioteca: substituídos, novos e removidos;
  - dependências do pom.xml adicionadas, removidas e com versão alterada, e a versão do Java;
  - possíveis quebras de compatibilidade para os projetos consumidores: classes removidas ou
    movidas e métodos públicos removidos ou com assinatura alterada.

Compara só o código oficial (tags do upstream): as adaptações do fork ao Java 8 não
aparecem aqui.
"""
import argparse
import json
import re
import subprocess
import sys

AZUL, VERDE, AMARELO, VERMELHO, CINZA, RESET = ("\033[0;34m", "\033[0;32m", "\033[1;33m",
                                                "\033[0;31m", "\033[0;90m", "\033[0m")
LIMITE_TERMINAL = 12   # itens por lista no terminal; o relatório HTML mostra todos


def git(*args):
    try:
        return subprocess.run(["git", *args], capture_output=True, check=True).stdout.decode(
            "utf-8", "replace")
    except (OSError, subprocess.CalledProcessError):
        return ""


class Arquivos:
    """Lê o conteúdo de arquivos em qualquer versão ("v1.0.68:pom.xml") com um único git cat-file."""

    def __init__(self):
        self.proc = subprocess.Popen(["git", "cat-file", "--batch"], stdin=subprocess.PIPE,
                                     stdout=subprocess.PIPE)

    def ler(self, ref):
        self.proc.stdin.write(ref.encode("utf-8") + b"\n")
        self.proc.stdin.flush()
        cab = self.proc.stdout.readline().split()
        if len(cab) < 3 or cab[-1] == b"missing":
            return ""
        dados = self.proc.stdout.read(int(cab[2]))
        self.proc.stdout.read(1)
        return dados.decode("utf-8", "replace")

    def fechar(self):
        self.proc.stdin.close()
        self.proc.wait()


def data_br(iso):
    return f"{iso[8:10]}/{iso[5:7]}/{iso[:4]}" if len(iso) >= 10 else iso


# ------------------------------------------------------------------ commits e áreas
MUNICIPIOS = {"nfsespsaopaulo": "São Paulo/SP", "nfsespbarueri": "Barueri/SP", "nfsescsaojose": "São José/SC"}
ORDEM_AREAS = ["NFS-e Nacional", "DANFSe", *MUNICIPIOS.values(), "Outros municípios", "Schemas (XSD)", "Geral",
               "Dependências/build", "Documentação", "Testes", "Outros"]


def areas_do_commit(arquivos):
    areas = set()
    for f in arquivos:
        fl = f.lower()
        if fl.startswith("src/test/"):
            areas.add("Testes")
        elif fl.startswith("src/main/resources/"):
            pacote = fl.split("/")[3].split("_")[0]   # ex.: "nfsenacional", "nfsespsaopaulo"
            areas.add("Schemas (XSD)")
            areas.add("NFS-e Nacional" if pacote == "nfsenacional" else MUNICIPIOS.get(pacote, "Geral"))
        elif fl.startswith("src/main/"):
            municipio = re.search(r"/municipal/([^/]+)", fl)
            if "danfse" in fl:
                areas.add("DANFSe")
            elif "/nfse/nacional/" in fl:
                areas.add("NFS-e Nacional")
            elif municipio:
                areas.add(MUNICIPIOS.get(municipio.group(1), "Outros municípios"))
            else:
                areas.add("Geral")
        elif fl == "pom.xml" or fl.startswith(".github/") or fl.startswith(".mvn"):
            areas.add("Dependências/build")
        elif fl.endswith(".md") or fl.startswith("docs/"):
            areas.add("Documentação")
    return sorted(areas or {"Outros"}, key=ORDEM_AREAS.index)


def ler_commits(intervalo):
    """Commits (sem merges e sem os automáticos de release) com mensagem completa e arquivos."""
    saida = git("log", "--no-merges", "--format=\x1e%h\x1f%an\x1f%cs\x1f%s\x1f%b\x1f", "--name-only", intervalo)
    commits = []
    for bloco in saida.split("\x1e")[1:]:
        campos = bloco.split("\x1f")
        if len(campos) < 6 or "[maven-release-plugin]" in campos[3]:
            continue
        hash_, autor, data, assunto, corpo, nomes = campos[:6]
        arquivos = [l.strip() for l in nomes.splitlines() if l.strip()]
        prs = re.findall(r"\(#(\d+)\)", assunto)
        commits.append({"hash": hash_, "autor": autor, "data": data, "assunto": assunto.strip(),
                        "corpo": corpo, "arquivos": arquivos, "pr": prs[-1] if prs else "",
                        "areas": areas_do_commit(arquivos)})
    return commits


# ------------------------------------------------------------------ Notas Técnicas
# As NTs da NFS-e têm só o número (001, 002...), sem o ano: exige o "NT"/"Nota Técnica" antes.
# Mesma regra do show_cronograma_nts, no script.
RE_NT = re.compile(r"(?i)(?<![a-z_])(?:NTs?|nota[\s_-]+t[ée]cnica)[\s_.:/-]*(?:SE[\s/\\-]*CGNFS-?e[\s_-]*)?"
                   r"(?:n[º°o.]*\s*)?(\d{3})(?!\d)")


def versao(txt):
    # "v1.02", "versão 1.03.01", "V1.0", "v. 1.00" -> (1, 2) / (1, 3, 1) / (1, 0) / (1, 0)
    m = re.search(r"(?i)(?:(?<![a-z])v|vers[aã]o)[.\s]*(\d+)\.(\d+)(?:\.(\d+))?", txt)
    return tuple(int(n) for n in m.groups() if n is not None) if m else None


def fmt_versao(v):
    return "v" + ".".join([str(v[0])] + [f"{n:02d}" for n in v[1:]]) if v else ""


def citacoes(commits):
    """{"009": [(versão ou None, commit), ...]} a partir das mensagens."""
    nts, vistas = {}, set()
    for c in commits:
        for linha in [c["assunto"]] + c["corpo"].splitlines():
            for m in RE_NT.finditer(linha):
                numero, v = m.group(1), versao(linha[m.end():m.end() + 30])
                if (numero, v, c["hash"]) not in vistas:
                    vistas.add((numero, v, c["hash"]))
                    nts.setdefault(numero, []).append((v, c))
    return nts


def comparar_nts(commits, commits_antes):
    no_intervalo = {c["hash"] for c in commits}
    resultado = []
    for numero, todas in citacoes(commits + commits_antes).items():
        lista = [(v, c) for v, c in todas if c["hash"] in no_intervalo]
        if not lista:
            continue
        v_depois = max((v for v, _ in lista if v), default=None)
        anteriores = [(v, c) for v, c in todas if c["hash"] not in no_intervalo]
        v_antes = max((v for v, _ in anteriores if v), default=None)
        if not anteriores:
            situacao, tipo = "Nova na biblioteca", "nova"
        elif v_depois and (not v_antes or v_depois > v_antes):
            situacao = (f"Atualizada: {fmt_versao(v_antes)} substituída pela {fmt_versao(v_depois)}"
                        if v_antes else f"Atualizada para a {fmt_versao(v_depois)}")
            tipo = "atualizada"
        else:
            situacao, tipo = "Ajustes, sem versão nova citada", "ajuste"
        prs = sorted({c["pr"] for _, c in lista if c["pr"]}, key=int)
        hashes = list(dict.fromkeys(c["hash"] for _, c in lista))
        resultado.append({"numero": numero, "antes": fmt_versao(v_antes),
                          "depois": fmt_versao(v_depois), "situacao": situacao, "tipo": tipo,
                          "prs": prs, "commits": hashes})
    ordem = {"atualizada": 0, "nova": 1, "ajuste": 2}
    resultado.sort(key=lambda n: (ordem[n["tipo"]], n["numero"]))
    return resultado


# ------------------------------------------------------------------ schemas (XSD) em uso
RECURSOS = "src/main/resources/"
SEFIN = "src/main/java/io/github/t3wv/nfse/nacional/WSSefinNFSe.java"
DPS_NACIONAL = "NFS-e Nacional (validação da DPS)"


def chave_natural(txt):
    return [int(p) if p.isdigit() else p for p in re.split(r"(\d+)", txt)]


def schemas_em_uso(arqs, tag):
    """{família: pasta}: a pasta do XSD com que o WSSefinNFSe valida a DPS e, dos municípios (cujos
    XSDs a biblioteca só distribui), a pasta de versão mais nova."""
    emuso = {}
    m = re.search(r'"(NFSe[^"]*)/[^"/]+\.xsd"', arqs.ler(f"{tag}:{SEFIN}"))
    if m:
        emuso[DPS_NACIONAL] = m.group(1)
    pastas = [l[len(RECURSOS):] for l in git("ls-tree", "-d", "--name-only", tag, RECURSOS).splitlines()]
    for pasta in sorted(pastas, key=chave_natural):
        prefixo = pasta.split("_")[0]
        if prefixo.lower() != "nfsenacional" and "_" in pasta:
            emuso[MUNICIPIOS.get(prefixo.lower(), prefixo) + " (pacote mais novo)"] = pasta
    return emuso


def comparar_schemas(arqs, de, para):
    antes, depois = schemas_em_uso(arqs, de), schemas_em_uso(arqs, para)
    resultado = []
    for fam in list(dict.fromkeys(list(depois) + list(antes))):
        a, d = antes.get(fam, ""), depois.get(fam, "")
        if a == d:
            situacao, tipo = "Sem alteração", "igual"
        elif a and d:
            situacao, tipo = f"Substituído: {a} → {d}", "substituido"
        elif d:
            situacao, tipo = "Novo", "novo"
        else:
            situacao, tipo = "Removido", "removido"
        origem = ""
        if d and d != a:
            # Commit que trouxe o pacote novo (o assunto costuma citar a NT)
            log = git("log", "--reverse", "--diff-filter=A", "--format=%h\x1f%s", f"{de}..{para}",
                      "--", f"{RECURSOS}{d}").splitlines()
            origem = log[0].replace("\x1f", " ") if log else ""
        resultado.append({"familia": fam, "antes": a, "depois": d, "situacao": situacao, "tipo": tipo,
                          "origem": origem})
    ordem = {"substituido": 0, "novo": 1, "removido": 2, "igual": 3}
    resultado.sort(key=lambda s: ordem[s["tipo"]])
    pastas = lambda tag: set(git("ls-tree", "-d", "--name-only", tag, RECURSOS).splitlines())
    pastas_novas = sorted(p[len(RECURSOS):] for p in pastas(para) - pastas(de))
    return resultado, pastas_novas


# ------------------------------------------------------------------ dependências (pom.xml)
def ler_pom(texto):
    texto = re.sub(r"(?s)<!--.*?-->", "", texto)
    props = dict(re.findall(r"<([\w.-]+)>([^<]*)</\1>",
                            (re.search(r"(?s)<properties>(.*?)</properties>", texto) or [None, ""])[1]))
    texto = re.sub(r"(?s)<build>.*?</build>", "", texto)
    texto = re.sub(r"(?s)<exclusions>.*?</exclusions>", "", texto)
    deps = {}
    for bloco in re.findall(r"(?s)<dependency>(.*?)</dependency>", texto):
        campo = lambda n: (re.search(rf"<{n}>\s*([^<]*?)\s*</{n}>", bloco) or [None, ""])[1]
        versao_dep = re.sub(r"\$\{([^}]+)\}", lambda m: props.get(m.group(1), m.group(0)), campo("version"))
        deps[f'{campo("groupId")}:{campo("artifactId")}'] = {"versao": versao_dep, "escopo": campo("scope") or "compile"}
    return props, deps


def comparar_dependencias(arqs, de, para):
    props_a, deps_a = ler_pom(arqs.ler(f"{de}:pom.xml"))
    props_d, deps_d = ler_pom(arqs.ler(f"{para}:pom.xml"))
    resultado = []
    for nome in sorted(set(deps_a) | set(deps_d)):
        a, d = deps_a.get(nome), deps_d.get(nome)
        if a and d and a["versao"] == d["versao"]:
            continue
        if a and d:
            situacao, tipo = "Versão alterada", "alterada"
        elif d:
            situacao, tipo = "Adicionada", "adicionada"
        else:
            situacao, tipo = "Removida", "removida"
        resultado.append({"artefato": nome, "antes": a["versao"] if a else "", "depois": d["versao"] if d else "",
                          "escopo": (d or a)["escopo"], "situacao": situacao, "tipo": tipo})
    ordem = {"removida": 0, "adicionada": 1, "alterada": 2}
    resultado.sort(key=lambda r: (ordem[r["tipo"]], r["escopo"] == "test", r["artefato"]))
    java = {"antes": props_a.get("java.version", ""), "depois": props_d.get("java.version", "")}
    return resultado, java


# ------------------------------------------------------------------ compatibilidade (API pública)
RE_METODO = re.compile(r"(?m)^[ \t]*public\s+((?:(?:static|final|abstract|synchronized|default|native)\s+)*)"
                       r"(?:<[^>{;]*>\s+)?([\w.$<>\[\]?, ]+?\s+)?(\w+)\s*\(([^)]*)\)\s*(?:throws[^{;]*)?[{;]")
PALAVRAS = {"class", "interface", "enum", "record", "new", "return", "if", "for", "while", "switch"}


def sem_comentarios(fonte):
    fonte = re.sub(r"(?s)/\*.*?\*/", "", fonte)
    return re.sub(r"(?m)//[^\n]*", "", fonte)


def tipos_parametros(params):
    tipos, nivel, atual = [], 0, ""
    for ch in params + ",":
        if ch == "<":
            nivel += 1
        elif ch == ">":
            nivel -= 1
        if ch == "," and nivel == 0:
            p = re.sub(r"@\w+(\([^)]*\))?|\bfinal\b", "", atual).strip()
            if p:
                partes = p.rsplit(None, 1)
                tipos.append(re.sub(r"\s+", "", partes[0]) if len(partes) == 2 else p)
            atual = ""
        else:
            atual += ch
    return tipos


def assinaturas(fonte):
    """{"nome(tipos)": "retorno nome(tipos)"} dos métodos e construtores públicos."""
    resultado = {}
    for m in RE_METODO.finditer(sem_comentarios(fonte)):
        retorno, nome = (m.group(2) or "").strip(), m.group(3)
        if nome in PALAVRAS or retorno in PALAVRAS:
            continue
        chave = f"{nome}({', '.join(tipos_parametros(m.group(4)))})"
        resultado[chave] = f"{retorno} {chave}".strip()
    return resultado


def eh_publica(fonte):
    return bool(re.search(r"(?m)^\s*public\s+(?:(?:abstract|final|static)\s+)*(?:class|interface|enum|record|@interface)\b",
                          sem_comentarios(fonte)))


def classe(caminho):
    return re.sub(r"^src/main/java/|\.java$", "", caminho).replace("/", ".")


def comparar_api(arqs, de, para):
    removidas, movidas, metodos, novas = [], [], [], 0
    for linha in git("diff", "-M", "--name-status", de, para, "--", "src/main/java").splitlines():
        partes = linha.split("\t")
        st = partes[0][:1]
        if st == "A":
            novas += 1
        elif st == "D":
            if eh_publica(arqs.ler(f"{de}:{partes[1]}")):
                removidas.append(classe(partes[1]))
        elif st == "R":
            if classe(partes[1]) != classe(partes[2]):
                movidas.append({"antes": classe(partes[1]), "depois": classe(partes[2])})
        elif st == "M":
            antigo = arqs.ler(f"{de}:{partes[1]}")
            if not eh_publica(antigo):
                continue
            a, d = assinaturas(antigo), assinaturas(arqs.ler(f"{para}:{partes[1]}"))
            por_nome = {}
            for chave, sig in d.items():
                por_nome.setdefault(chave.split("(")[0], []).append(sig)
            for chave in sorted(set(a) - set(d)):
                # Mesma assinatura só com outro retorno também quebra quem usa o retorno
                parecidas = [s for s in por_nome.get(chave.split("(")[0], []) if s not in a.values()]
                metodos.append({"classe": classe(partes[1]), "antes": a[chave], "agora": parecidas,
                                "situacao": "Alterado" if parecidas else "Removido"})
    return {"classes_removidas": sorted(removidas),
            "classes_movidas": movidas, "classes_novas": novas, "metodos": metodos}


# ------------------------------------------------------------------ comparação completa
def comparar(arqs, de, para, rotulo):
    commits = ler_commits(f"{de}..{para}")
    commits_antes = ler_commits(de)
    areas = {}
    for c in commits:
        for a in c["areas"]:
            areas[a] = areas.get(a, 0) + 1
    numstat = git("diff", "--shortstat", de, para, "--", "src/main")
    tags = [t for t in git("tag", "-l", "v[0-9]*", "--merged", para, "--sort=v:refname").split()
            if t not in git("tag", "-l", "v[0-9]*", "--merged", de).split()]
    schemas, pastas_novas = comparar_schemas(arqs, de, para)
    deps, java = comparar_dependencias(arqs, de, para)
    titulo = f"Diferenças entre as versões {de.lstrip('v')} e {para.lstrip('v')} ({rotulo})"
    return {
        "titulo": titulo, "rotulo": rotulo,
        "de": {"tag": de, "data": git("log", "-1", "--format=%cs", de).strip()},
        "para": {"tag": para, "data": git("log", "-1", "--format=%cs", para).strip()},
        "versoes_publicadas": [t.lstrip("v") for t in tags],
        "resumo": {"commits": len(commits), "prs": len({c["pr"] for c in commits if c["pr"]}),
                   "autores": len({c["autor"] for c in commits}), "arquivos_src_main": numstat.strip()},
        "areas": [{"area": a, "commits": areas[a]} for a in ORDEM_AREAS if a in areas],
        "commits": [{k: c[k] for k in ("hash", "pr", "autor", "data", "assunto", "areas")} for c in commits],
        "nts": comparar_nts(commits, commits_antes),
        "schemas": schemas, "schemas_pastas_novas": pastas_novas,
        "dependencias": deps, "java": java,
        "api": comparar_api(arqs, de, para),
    }


def lista(itens, fmt, cor=""):
    for item in itens[:LIMITE_TERMINAL]:
        print(f"      {cor}{fmt(item)}{RESET if cor else ''}")
    if len(itens) > LIMITE_TERMINAL:
        print(f"      {CINZA}... e mais {len(itens) - LIMITE_TERMINAL} (todos no relatório HTML){RESET}")


REPO_UPSTREAM = "https://github.com/t3wv/nfse"   # notas de cada versão: <repo>/releases/tag/vX.Y.Z


def imprimir(c):
    r = c["resumo"]
    print()
    print(f"{AZUL}--- {c['titulo']} ---{RESET}")
    print(f"  - Versão {c['de']['tag'].lstrip('v')} ({data_br(c['de']['data'])}) → {c['para']['tag'].lstrip('v')} "
          f"({data_br(c['para']['data'])}): {len(c['versoes_publicadas'])} versão(ões) publicada(s) "
          f"({' a '.join(dict.fromkeys([c['versoes_publicadas'][0], c['versoes_publicadas'][-1]])) if c['versoes_publicadas'] else '-'}), "
          f"{r['commits']} commits, {r['prs']} Pull Requests.")
    print(f"      Notas da versão {c['para']['tag'].lstrip('v')}: {REPO_UPSTREAM}/releases/tag/{c['para']['tag']}")
    if r["arquivos_src_main"]:
        print(f"      Código e recursos (src/main): {r['arquivos_src_main']}")
    print("  - Áreas alteradas (commits): " + ", ".join(f"{a['area']} {a['commits']}" for a in c["areas"]))

    nts = c["nts"]
    qtd = {t: sum(1 for n in nts if n["tipo"] == t) for t in ("atualizada", "nova", "ajuste")}
    print(f"  - {AMARELO if qtd['atualizada'] or qtd['nova'] else VERDE}Notas Técnicas citadas nos commits: "
          f"{qtd['atualizada']} atualizada(s) (versão anterior substituída), {qtd['nova']} nova(s), "
          f"{qtd['ajuste']} com ajustes.{RESET}")
    lista(nts, lambda n: f"NT {n['numero']}: {n['situacao']}"
          + (f" — PRs {', '.join('#' + p for p in n['prs'])}" if n["prs"] else ""))

    mud = [s for s in c["schemas"] if s["tipo"] != "igual"]
    print(f"  - {AMARELO if mud else VERDE}Pacotes de schemas (XSD): "
          f"{len(mud)} alteração(ões).{RESET}")
    lista(mud, lambda s: f"{s['familia']}: {s['situacao'] if s['tipo'] != 'novo' else 'novo: ' + s['depois']}")

    deps = c["dependencias"]
    java = c["java"]
    print(f"  - {AMARELO if deps else VERDE}Dependências do pom.xml: {len(deps)} alteração(ões)"
          + (f"; java.version {java['antes']} → {java['depois']}" if java["antes"] != java["depois"] else "")
          + f".{RESET}")
    lista(deps, lambda d: f"{d['situacao']}: {d['artefato']} "
          + (f"{d['antes']} → {d['depois']}" if d["tipo"] == "alterada" else d["antes"] or d["depois"])
          + (" (testes)" if d["escopo"] == "test" else ""))
    if any(d["tipo"] == "removida" and d["escopo"] != "test" for d in deps):
        print(f"      {AMARELO}Dependência removida também deixa de trazer as que vinham junto com ela (transitivas):"
              f" se um projeto consumidor usa alguma delas, declare-a no pom.xml dele.{RESET}")

    api = c["api"]
    quebras = len(api["classes_removidas"]) + len(api["classes_movidas"]) + len(api["metodos"])
    print(f"  - {VERMELHO if quebras else VERDE}Possíveis quebras de compatibilidade para os projetos consumidores: "
          f"{len(api['classes_removidas'])} classe(s) removida(s)"
          + f", {len(api['classes_movidas'])} movida(s)/renomeada(s), "
          f"{len(api['metodos'])} método(s) público(s) removido(s) ou alterado(s).{RESET}"
          f" ({api['classes_novas']} classe(s) nova(s).)")
    lista(api["classes_removidas"], lambda x: f"classe removida: {x}")
    lista(api["classes_movidas"], lambda x: f"classe movida: {x['antes']} → {x['depois']}")
    lista(api["metodos"], lambda m: f"{m['classe'].rsplit('.', 1)[-1]}.{m['antes']}"
          + (f" → {m['agora'][0]}" if m["agora"] else " (removido)"))
    print(f"    {CINZA}Comparação entre as versões oficiais (tags do upstream): as adaptações do fork não entram aqui."
          f" Lista completa de commits no relatório HTML.{RESET}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--par", nargs=3, action="append", metavar=("DE", "PARA", "ROTULO"), required=True)
    ap.add_argument("--json", default="")
    a = ap.parse_args()
    arqs = Arquivos()
    comparacoes = []
    try:
        for de, para, rotulo in a.par:
            c = comparar(arqs, de, para, rotulo)
            imprimir(c)
            comparacoes.append(c)
    finally:
        arqs.fechar()
    if a.json:
        with open(a.json, "w", encoding="utf-8") as f:
            json.dump(comparacoes, f, ensure_ascii=False)
    return 0


if __name__ == "__main__":
    sys.exit(main())
