#!/usr/bin/env python3
"""
check_when_exhaustive.py — detecta expresiones `when` incompletas sobre los enums del proyecto.

POR QUÉ EXISTE.
Añadir un valor a un enum rompe, en silencio para quien lo añade, todos los `when` exhaustivos que
lo recorren. El compilador de Kotlin los señala uno a uno... si puedes compilar. Esta comprobación
no necesita el SDK de Android ni Gradle: lee el código fuente, encuentra los enums del proyecto y
comprueba que cada `when` que use sus valores los cubra todos o tenga `else`.

Se ejecuta sin dependencias:

    python3 tools/check_when_exhaustive.py

Código de salida 1 si encuentra alguno incompleto, para poder encadenarlo en CI.

No sustituye al compilador: es una red de seguridad barata para el error más común al ampliar un
enum, y sirve en entornos donde compilar el módulo completo no es posible.

ENUMS CON EL MISMO NOMBRE (3.2.0).
El proyecto tiene varios enums anidados que se llaman igual (`Verdict` en TimingAdvanceSanity y en
NeighbourReportingSanity, `Outcome`, `Decision`...). Hasta 3.1.8 se guardaba uno solo por nombre, el
último fichero leído, y el orden de lectura dependía del sistema de ficheros: el mismo código pasaba
en una máquina y fallaba en otra. Ahora se guardan todos, un `when` se juzga contra el enum de su
propio fichero si lo hay y, si no, basta con que cubra entero alguno de los que se llaman así. Los
ficheros se leen en orden alfabético. `autocomprobacion()` lo verifica en cada ejecución.
"""

import pathlib
import re
import sys

RAIZ = pathlib.Path(__file__).resolve().parent.parent / "app" / "src"


def enums_del_proyecto(ficheros):
    """{NombreEnum: [(fichero, {VALOR, ...}), ...]} para cada `enum class` declarado en el proyecto."""
    enums = {}
    for f, txt in ficheros:
        for m in re.finditer(r"enum\s+class\s+(\w+)[^{]*\{", txt):
            nombre = m.group(1)
            ini = m.end()
            prof, i = 1, ini
            while i < len(txt) and prof > 0:
                if txt[i] == "{":
                    prof += 1
                elif txt[i] == "}":
                    prof -= 1
                i += 1
            cuerpo = txt[ini:i]
            # Los valores van antes del primer ';' (si lo hay): después vienen miembros.
            cabecera = cuerpo.split(";")[0]
            # Se descartan comentarios para no confundir palabras en mayúsculas del texto.
            cabecera = re.sub(r"/\*.*?\*/", " ", cabecera, flags=re.S)
            cabecera = re.sub(r"//[^\n]*", " ", cabecera)
            # Los argumentos del constructor (`ALL(setOf(Otro.VALOR))`) no son valores del enum: se
            # quitan los paréntesis, del más interno al más externo.
            while True:
                limpia = re.sub(r"\([^()]*\)", " ", cabecera)
                if limpia == cabecera:
                    break
                cabecera = limpia
            valores = set(re.findall(r"\b([A-Z][A-Z0-9_]{1,})\b", cabecera))
            if valores:
                enums.setdefault(nombre, []).append((f, valores))
    return enums


def faltantes(declarados, fichero, usados):
    """
    Valores que le faltan a un `when` que usa [usados] de un enum con ese nombre.

    [declarados] son todos los enums con ese nombre. Si uno está declarado en el mismo fichero que
    el `when`, es ese. Si no, se toman los que contienen todos los valores usados (los demás no
    pueden ser el del `when`) y basta con cubrir entero uno de ellos: se devuelve el conjunto de
    faltantes más pequeño. Ante la duda, callar es mejor que avisar en falso.
    """
    propios = [v for f, v in declarados if f == fichero]
    candidatos = propios or [v for _, v in declarados if usados <= v] or [v for _, v in declarados]
    return min((v - usados for v in candidatos), key=len)


def bloques_when(txt):
    """Cada `when (...) { ... }` del fichero, como (línea, cuerpo)."""
    for m in re.finditer(r"\bwhen\s*\([^)]*\)\s*\{", txt):
        ini = m.end()
        prof, i = 1, ini
        while i < len(txt) and prof > 0:
            if txt[i] == "{":
                prof += 1
            elif txt[i] == "}":
                prof -= 1
            i += 1
        yield txt[: m.start()].count("\n") + 1, txt[ini:i]


def revisar(ficheros):
    """(incompletos, revisados) para una lista de (fichero, texto)."""
    enums = enums_del_proyecto(ficheros)
    incompletos = []
    revisados = 0
    for f, txt in ficheros:
        for linea, cuerpo in bloques_when(txt):
            tiene_else = re.search(r"^\s*else\s*->", cuerpo, re.M) is not None
            # `null ->` cierra la exhaustividad de un `when` sobre un tipo anulable.
            tiene_null = re.search(r"^\s*null\s*->", cuerpo, re.M) is not None
            cubierto = False
            for nombre, declarados in enums.items():
                # Nombre completo: "Outcome" no debe casar dentro de "RestoreOutcome".
                usados = set(re.findall(rf"(?<![A-Za-z0-9_]){nombre}\.([A-Z][A-Z0-9_]*)\s*->", cuerpo))
                if not usados:
                    continue
                cubierto = True
                revisados += 1
                faltan = faltantes(declarados, f, usados)
                if faltan and not (tiene_else or tiene_null):
                    incompletos.append((f, linea, nombre, sorted(faltan)))

            # Ramas sin cualificar: `when (this)` dentro del propio enum, o un `when` sobre una
            # variable ya tipada. Solo se juzga si esas ramas encajan con UN enum y con ninguno
            # más — si hay ambigüedad, callarse es mejor que avisar en falso.
            if cubierto:
                continue
            desnudas = set(re.findall(r"^\s*([A-Z][A-Z0-9_]{1,})\s*->", cuerpo, re.M))
            if not desnudas:
                continue
            candidatos = [(n, v) for n, declarados in enums.items() for _, v in declarados if desnudas <= v]
            if len(candidatos) != 1:
                continue
            nombre, valores = candidatos[0]
            revisados += 1
            faltan = valores - desnudas
            if faltan and not (tiene_else or tiene_null):
                incompletos.append((f, linea, nombre, sorted(faltan)))

    return incompletos, revisados


def autocomprobacion():
    """Casos sintéticos que la herramienta debe resolver igual en cualquier orden de ficheros."""
    a = ("A.kt", "object A { enum class Verdict { UNKNOWN, REAL, STUB }\n"
                 "fun f(v: Verdict) = when (v) {\n Verdict.UNKNOWN -> 0\n Verdict.REAL -> 1\n Verdict.STUB -> 2\n} }")
    b = ("B.kt", "object B { enum class Verdict { UNKNOWN, REAL, NO_NEIGHBOURS }\n"
                 "fun f(v: Verdict) = when (v) {\n Verdict.UNKNOWN -> 0\n Verdict.REAL -> 1\n Verdict.NO_NEIGHBOURS -> 2\n} }")
    incompleto = ("C.kt", "object C { enum class Estado { UNO, DOS, TRES }\n"
                          "fun f(e: Estado) = when (e) {\n Estado.UNO -> 0\n Estado.DOS -> 1\n} }")
    ajeno = ("D.kt", "fun g(v: B.Verdict) = when (v) {\n Verdict.UNKNOWN -> 0\n Verdict.NO_NEIGHBOURS -> 1\n}")
    con_else = ("E.kt", "fun h(e: C.Estado) = when (e) {\n Estado.UNO -> 0\n else -> 1\n}")
    for orden in ([a, b], [b, a]):
        if revisar(orden)[0]:
            return "dos enums con el mismo nombre: un `when` completo se da por incompleto"
    encontrados = revisar([a, b, incompleto])[0]
    if [(f, n, faltan) for f, _, n, faltan in encontrados] != [("C.kt", "Estado", ["TRES"])]:
        return "no se detecta un `when` incompleto"
    encontrados = revisar([b, a, ajeno])[0]
    if [(f, n, faltan) for f, _, n, faltan in encontrados] != [("D.kt", "Verdict", ["REAL"])]:
        return "un `when` de otro fichero no se juzga contra el enum que contiene sus valores"
    if revisar([incompleto, con_else])[0] != revisar([incompleto])[0]:
        return "un `when` con else se da por incompleto"
    return None


def main():
    fallo = autocomprobacion()
    if fallo:
        print(f"AUTOCOMPROBACIÓN FALLIDA: {fallo}")
        return 1

    ficheros = [(f, f.read_text(encoding="utf-8")) for f in sorted(RAIZ.rglob("*.kt"))]
    enums = enums_del_proyecto(ficheros)
    if not enums:
        print("No se ha encontrado ningún enum. ¿Ruta incorrecta?")
        return 1

    print(f"Enums del proyecto: {', '.join(sorted(enums))}\n")
    repetidos = sorted(n for n, d in enums.items() if len(d) > 1)
    if repetidos:
        print(f"Nombres con varios enums (cada `when` se juzga contra el suyo): {', '.join(repetidos)}\n")

    incompletos, revisados = revisar(ficheros)

    for f, linea, nombre, faltan in incompletos:
        rel = f.relative_to(RAIZ.parent.parent)
        print(f"  [FALLO] {rel}:{linea} — when sobre {nombre} sin {', '.join(faltan)}")

    print(f"\n{revisados} expresión(es) `when` sobre enums revisadas.")
    if incompletos:
        print(f"RESULTADO: {len(incompletos)} incompleta(s).")
        return 1
    print("RESULTADO: todas cubren su enum o tienen else.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
