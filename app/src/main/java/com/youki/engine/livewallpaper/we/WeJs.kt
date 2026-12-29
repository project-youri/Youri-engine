package com.youki.engine.livewallpaper.we

import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.sqrt

/**
 * A JavaScript interpreter for Wallpaper Engine SceneScripts (clocks, animated properties …). The device has no JS
 * engine, and the scripts creators share use a well-defined subset of the language: variables, functions and
 * arrow functions, closures, if/for/while/switch/try, template strings, arrays, objects, Date, Math, and the
 * Wallpaper Engine objects (engine, thisLayer, Vec2/3/4, WEMath, WEColor, shared, input).
 * Whatever is not supported throws [JsUnsupported] so the caller can fall back and report it.
 * Not thread-safe: one script instance = one thread at a time.
 */
class JsUnsupported(msg: String) : Exception(msg)

object WeJs {
    // ── values ──────────────────────────────────────────────────────────────────
    object Undefined { override fun toString() = "undefined" }
    class JsObj(val map: LinkedHashMap<String, Any?> = LinkedHashMap())
    class JsArr(val list: MutableList<Any?> = ArrayList())
    class JsDate(val cal: Calendar)
    class JsVec(val v: DoubleArray)                                    // Vec2 / Vec3 / Vec4 (x y z w ≡ r g b a)
    class Native(val fn: (List<Any?>) -> Any?)
    /** An object backed by Kotlin code (thisLayer, engine …): every read/write goes through these lambdas. */
    class JsHost(val get: (String) -> Any?, val set: (String, Any?) -> Unit = { _, _ -> }, val has: (String) -> Boolean = { true })
    class Func(val params: List<Pair<String, Node?>>, val body: List<Node>, val expr: Node?, val env: Env?)
    private class PropsBuilder(val props: JsObj = JsObj())
    private class ReturnSignal(val value: Any?) : Exception(null, null, false, false)
    private object BreakSignal : Exception(null, null, false, false) { private fun readResolve(): Any = BreakSignal }
    private object ContinueSignal : Exception(null, null, false, false) { private fun readResolve(): Any = ContinueSignal }
    private class ThrowSignal(val value: Any?) : Exception(null, null, false, false)

    fun vec(vararg d: Double) = JsVec(d)
    fun native(fn: (List<Any?>) -> Any?) = Native(fn)
    fun obj(vararg kv: Pair<String, Any?>) = JsObj(LinkedHashMap(kv.toMap()))

    // ── lexer ───────────────────────────────────────────────────────────────────
    class Tok(val kind: Char, val text: String)       // n number, s string, t template, i ident, p punct, e end

    private val PUNCT = listOf(">>>=", "===", "!==", "**=", "...", ">>>", "<<=", ">>=", "==", "!=", "<=", ">=", "&&", "||", "??", "?.",
        "+=", "-=", "*=", "/=", "%=", "&=", "|=", "^=", "++", "--", "**", "<<", ">>", "=>",
        "{", "}", "(", ")", "[", "]", ";", ",", ".", "?", ":", "+", "-", "*", "/", "%", "<", ">", "=", "!", "&", "|", "^", "~")

    private fun lex(src: String): List<Tok> {
        val out = ArrayList<Tok>()
        var i = 0
        while (i < src.length) {
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c == '/' && src.startsWith("//", i) -> { while (i < src.length && src[i] != '\n') i++ }
                c == '/' && src.startsWith("/*", i) -> { val e = src.indexOf("*/", i + 2); i = if (e < 0) src.length else e + 2 }
                c.isDigit() || (c == '.' && i + 1 < src.length && src[i + 1].isDigit()) -> {
                    var j = i
                    if (c == '0' && i + 1 < src.length && (src[i + 1] == 'x' || src[i + 1] == 'X')) {
                        j = i + 2; while (j < src.length && (src[j].isDigit() || src[j].lowercaseChar() in 'a'..'f')) j++
                        out.add(Tok('n', src.substring(i, j).substring(2).toLong(16).toString())); i = j
                    } else {
                        while (j < src.length && (src[j].isDigit() || src[j] == '.')) j++
                        if (j < src.length && (src[j] == 'e' || src[j] == 'E')) {
                            var k = j + 1
                            if (k < src.length && (src[k] == '+' || src[k] == '-')) k++
                            if (k < src.length && src[k].isDigit()) { while (k < src.length && src[k].isDigit()) k++; j = k }
                        }
                        out.add(Tok('n', src.substring(i, j))); i = j
                    }
                }
                c == '"' || c == '\'' -> {
                    val sb = StringBuilder(); var j = i + 1
                    while (j < src.length && src[j] != c) {
                        if (src[j] == '\\' && j + 1 < src.length) { j++; sb.append(escape(src[j])) } else sb.append(src[j])
                        j++
                    }
                    out.add(Tok('s', sb.toString())); i = j + 1
                }
                c == '`' -> {                                                  // template literal: kept raw, split by the parser
                    var j = i + 1; var depth = 0
                    while (j < src.length && !(src[j] == '`' && depth == 0)) {
                        if (src[j] == '\\') j++
                        else if (src.startsWith("\${", j)) { depth++; j++ }
                        else if (src[j] == '}' && depth > 0) depth--
                        j++
                    }
                    out.add(Tok('t', src.substring(i + 1, j))); i = j + 1
                }
                c.isLetter() || c == '_' || c == '$' -> {
                    var j = i
                    while (j < src.length && (src[j].isLetterOrDigit() || src[j] == '_' || src[j] == '$')) j++
                    out.add(Tok('i', src.substring(i, j))); i = j
                }
                else -> {
                    val p = PUNCT.firstOrNull { src.startsWith(it, i) } ?: throw JsUnsupported("character '$c'")
                    if (p == "/" && regexAllowed(out)) throw JsUnsupported("regular expressions")
                    out.add(Tok('p', p)); i += p.length
                }
            }
        }
        out.add(Tok('e', ""))
        return out
    }

    private fun regexAllowed(t: List<Tok>): Boolean {
        val l = t.lastOrNull() ?: return true
        return when (l.kind) { 'n', 's', 't' -> false; 'i' -> l.text in setOf("return", "typeof", "case"); else -> l.text !in setOf(")", "]", "}") }
    }

    private fun escape(c: Char): Char = when (c) { 'n' -> '\n'; 't' -> '\t'; 'r' -> '\r'; '0' -> '\u0000'; 'b' -> '\b'; else -> c }

    // ── syntax tree ─────────────────────────────────────────────────────────────
    sealed class Node
    class Lit(val v: Any?) : Node()
    class Ident(val name: String) : Node()
    class ArrLit(val items: List<Node>) : Node()
    class ObjLit(val props: List<Triple<Node?, String?, Node>>) : Node()    // (computed key | static key, value)
    class Spread(val e: Node) : Node()
    class Member(val obj: Node, val prop: Node, val computed: Boolean, val optional: Boolean = false) : Node()
    class Call(val callee: Node, val args: List<Node>, val optional: Boolean = false) : Node()
    class New(val callee: Node, val args: List<Node>) : Node()
    class Unary(val op: String, val e: Node) : Node()
    class Bin(val op: String, val l: Node, val r: Node) : Node()
    class Cond(val c: Node, val a: Node, val b: Node) : Node()
    class Assign(val op: String, val target: Node, val value: Node) : Node()
    class Update(val op: String, val target: Node, val prefix: Boolean) : Node()
    class Template(val parts: List<String>, val exprs: List<Node>) : Node()
    class FuncExpr(val params: List<Pair<String, Node?>>, val body: List<Node>, val expr: Node?) : Node()
    class VarDecl(val decls: List<Pair<Node, Node?>>) : Node()                 // target = Ident | ArrLit | ObjLit pattern
    class FuncDecl(val name: String, val fn: FuncExpr) : Node()
    class If(val c: Node, val a: Node, val b: Node?) : Node()
    class For(val init: Node?, val cond: Node?, val step: Node?, val body: Node) : Node()
    class ForIn(val target: Node, val of: Boolean, val src: Node, val body: Node) : Node()
    class While(val c: Node, val body: Node, val doWhile: Boolean) : Node()
    class Switch(val d: Node, val cases: List<Pair<Node?, List<Node>>>) : Node()
    class Try(val body: Block, val param: String?, val handler: Block?, val fin: Block?) : Node()
    class Throw(val e: Node) : Node()
    class Return(val e: Node?) : Node()
    object Break : Node()
    object Continue : Node()
    class Block(val body: List<Node>) : Node()
    class ExprStmt(val e: Node) : Node()

    private class Parser(val t: List<Tok>) {
        var p = 0
        fun isP(s: String) = t[p].kind == 'p' && t[p].text == s
        fun isI(s: String) = t[p].kind == 'i' && t[p].text == s
        fun eatP(s: String): Boolean { if (isP(s)) { p++; return true }; return false }
        fun expectP(s: String) { if (!eatP(s)) throw JsUnsupported("expected '$s' near '${t[p].text}'") }
        fun ident(): String { val k = t[p]; if (k.kind != 'i') throw JsUnsupported("expected a name near '${k.text}'"); p++; return k.text }
        private fun semi() { eatP(";") }

        fun program(): List<Node> { val out = ArrayList<Node>(); while (t[p].kind != 'e') out.add(statement()); return out }

        fun statement(): Node {
            if (isI("export")) { p++; if (isI("default")) p++ }
            if (isI("import")) {                                                // import … from '…';  – the WE modules are built in
                while (t[p].kind != 'e' && !isP(";") && !(t[p].kind == 's' && t[p - 1].text == "from")) p++
                if (t[p].kind == 's') p++
                semi(); return Block(emptyList())
            }
            val k = t[p]
            if (k.kind == 'p') {
                if (k.text == "{") return block()
                if (k.text == ";") { p++; return Block(emptyList()) }
            }
            if (k.kind == 'i') when (k.text) {
                "var", "let", "const" -> { val d = varDecl(); semi(); return d }
                "function" -> { p++; val name = ident(); return FuncDecl(name, funcRest()) }
                "if" -> {
                    p++; expectP("("); val c = expr(); expectP(")")
                    val a = statement(); val b = if (isI("else")) { p++; statement() } else null
                    return If(c, a, b)
                }
                "for" -> {
                    p++; expectP("(")
                    if ((isI("var") || isI("let") || isI("const")) && t[p + 2].kind == 'i' && (t[p + 2].text == "of" || t[p + 2].text == "in")) {
                        p++; val name = ident(); val of = t[p].text == "of"; p++
                        val src = expr(); expectP(")")
                        return ForIn(Ident(name), of, src, statement())
                    }
                    val init = if (isP(";")) null else if (isI("var") || isI("let") || isI("const")) varDecl() else ExprStmt(expr())
                    expectP(";"); val c = if (isP(";")) null else expr(); expectP(";")
                    val step = if (isP(")")) null else expr(); expectP(")")
                    return For(init, c, step, statement())
                }
                "while" -> { p++; expectP("("); val c = expr(); expectP(")"); return While(c, statement(), false) }
                "do" -> {
                    p++; val body = statement()
                    if (!isI("while")) throw JsUnsupported("do without while")
                    p++; expectP("("); val c = expr(); expectP(")"); semi(); return While(c, body, true)
                }
                "switch" -> {
                    p++; expectP("("); val d = expr(); expectP(")"); expectP("{")
                    val cases = ArrayList<Pair<Node?, List<Node>>>()
                    while (!isP("}")) {
                        val label: Node? = if (isI("case")) { p++; expr() } else if (isI("default")) { p++; null } else throw JsUnsupported("bad switch")
                        expectP(":")
                        val body = ArrayList<Node>()
                        while (!isP("}") && !isI("case") && !isI("default")) body.add(statement())
                        cases.add(label to body)
                    }
                    p++; return Switch(d, cases)
                }
                "try" -> {
                    p++; val body = block(); var param: String? = null; var handler: Block? = null; var fin: Block? = null
                    if (isI("catch")) { p++; if (eatP("(")) { param = ident(); expectP(")") }; handler = block() }
                    if (isI("finally")) { p++; fin = block() }
                    return Try(body, param, handler, fin)
                }
                "throw" -> { p++; val e = expr(); semi(); return Throw(e) }
                "break" -> { p++; semi(); return Break }
                "continue" -> { p++; semi(); return Continue }
                "return" -> {
                    p++
                    val e = if (isP(";") || isP("}") || t[p].kind == 'e') null else expr()
                    semi(); return Return(e)
                }
                "class", "async", "await", "yield", "with" -> throw JsUnsupported("'${k.text}'")
            }
            val e = expr(); semi(); return ExprStmt(e)
        }

        fun block(): Block {
            expectP("{"); val out = ArrayList<Node>()
            while (!isP("}")) { if (t[p].kind == 'e') throw JsUnsupported("unclosed block"); out.add(statement()) }
            p++; return Block(out)
        }

        fun varDecl(): VarDecl {
            p++
            val d = ArrayList<Pair<Node, Node?>>()
            do {
                val target: Node = if (isP("{") || isP("[")) primary() else Ident(ident())
                d.add(target to if (eatP("=")) assign() else null)
            } while (eatP(","))
            return VarDecl(d)
        }

        fun params(): List<Pair<String, Node?>> {
            val ps = ArrayList<Pair<String, Node?>>()
            while (!isP(")")) { val n = ident(); ps.add(n to if (eatP("=")) assign() else null); if (!eatP(",")) break }
            expectP(")"); return ps
        }

        fun funcRest(): FuncExpr { expectP("("); val ps = params(); return FuncExpr(ps, block().body, null) }

        fun expr(): Node {
            var e = assign()
            while (isP(",")) { p++; val r = assign(); e = Bin(",", e, r) }
            return e
        }

        fun assign(): Node {
            arrowAhead()?.let { return it }
            val l = cond()
            for (op in listOf("=", "+=", "-=", "*=", "/=", "%=", "**=", "&=", "|=", "^=", "<<=", ">>=")) if (isP(op)) {
                p++
                if (l !is Ident && l !is Member) throw JsUnsupported("bad assignment target")
                return Assign(op, l, assign())
            }
            return l
        }

        /** `x => …`, `(a, b) => …` */
        fun arrowAhead(): Node? {
            val start = p
            val ps: List<Pair<String, Node?>>
            if (t[p].kind == 'i' && t[p + 1].kind == 'p' && t[p + 1].text == "=>") { ps = listOf(ident() to null) }
            else if (isP("(")) {
                var depth = 0; var q = p
                while (q < t.size) {
                    if (t[q].kind == 'p' && t[q].text == "(") depth++
                    if (t[q].kind == 'p' && t[q].text == ")") { depth--; if (depth == 0) break }
                    q++
                }
                if (q + 1 >= t.size || !(t[q + 1].kind == 'p' && t[q + 1].text == "=>")) return null
                p++; ps = params()
            } else return null
            if (!eatP("=>")) { p = start; return null }
            return if (isP("{")) FuncExpr(ps, block().body, null) else FuncExpr(ps, emptyList(), assign())
        }

        fun cond(): Node {
            val c = bin(0)
            if (eatP("?")) { val a = assign(); expectP(":"); return Cond(c, a, assign()) }
            return c
        }

        private val levels = listOf(listOf("??"), listOf("||"), listOf("&&"), listOf("|"), listOf("^"), listOf("&"),
            listOf("==", "!=", "===", "!=="), listOf("<", ">", "<=", ">=", "in"), listOf("<<", ">>", ">>>"),
            listOf("+", "-"), listOf("*", "/", "%"))

        fun bin(level: Int): Node {
            if (level >= levels.size) return power()
            var l = bin(level + 1)
            while (true) {
                val k = t[p]
                val hit = (k.kind == 'p' || (k.kind == 'i' && k.text == "in")) && k.text in levels[level]
                if (!hit) return l
                p++; l = Bin(k.text, l, bin(level + 1))
            }
        }

        fun power(): Node { val b = unary(); return if (eatP("**")) Bin("**", b, power()) else b }

        fun unary(): Node {
            if (t[p].kind == 'p' && t[p].text in listOf("!", "-", "+", "~")) { val op = t[p].text; p++; return Unary(op, unary()) }
            if (isP("++") || isP("--")) { val op = t[p].text; p++; return Update(op, unary(), true) }
            if (isI("typeof") || isI("void")) { val op = t[p].text; p++; return Unary(op, unary()) }
            return postfix()
        }

        fun postfix(): Node {
            var e = if (isI("new")) {
                p++
                val callee = memberOnly()
                New(callee, if (eatP("(")) args() else emptyList())
            } else primary()
            while (true) {
                e = when {
                    eatP(".") -> Member(e, Lit(ident()), false)
                    eatP("?.") -> if (eatP("(")) Call(e, args(), true) else if (eatP("[")) { val i = expr(); expectP("]"); Member(e, i, true, true) } else Member(e, Lit(ident()), false, true)
                    eatP("[") -> { val i = expr(); expectP("]"); Member(e, i, true) }
                    eatP("(") -> Call(e, args())
                    t[p].kind == 't' -> throw JsUnsupported("tagged templates")
                    isP("++") || isP("--") -> { val op = t[p].text; p++; Update(op, e, false) }
                    else -> return e
                }
            }
        }

        fun memberOnly(): Node {
            var e: Node = primary()
            while (isP(".")) { p++; e = Member(e, Lit(ident()), false) }
            return e
        }

        fun args(): List<Node> {
            val a = ArrayList<Node>()
            while (!isP(")")) { a.add(if (eatP("...")) Spread(assign()) else assign()); if (!eatP(",")) break }
            expectP(")"); return a
        }

        fun primary(): Node {
            val k = t[p]
            when (k.kind) {
                'n' -> { p++; return Lit(k.text.toDouble()) }
                's' -> { p++; return Lit(k.text) }
                't' -> { p++; return template(k.text) }
                'i' -> {
                    p++
                    return when (k.text) {
                        "true" -> Lit(true); "false" -> Lit(false); "null" -> Lit(null); "undefined" -> Lit(Undefined)
                        "function" -> { if (t[p].kind == 'i') p++; funcRest() }
                        "this" -> Ident("this")
                        else -> Ident(k.text)
                    }
                }
                'p' -> {
                    if (k.text == "(") { p++; val e = expr(); expectP(")"); return e }
                    if (k.text == "[") {
                        p++; val items = ArrayList<Node>()
                        while (!isP("]")) { items.add(if (eatP("...")) Spread(assign()) else assign()); if (!eatP(",")) break }
                        expectP("]"); return ArrLit(items)
                    }
                    if (k.text == "{") {
                        p++
                        val props = ArrayList<Triple<Node?, String?, Node>>()
                        while (!isP("}")) {
                            if (eatP("...")) { props.add(Triple(null, null, Spread(assign()))) }
                            else if (isP("[")) { p++; val ke = expr(); expectP("]"); expectP(":"); props.add(Triple(ke, null, assign())) }
                            else {
                                val kt = t[p]; p++
                                if (kt.kind != 'i' && kt.kind != 's' && kt.kind != 'n') throw JsUnsupported("bad object key")
                                val key = kt.text
                                when {
                                    eatP(":") -> props.add(Triple(null, key, assign()))
                                    isP("(") -> { p++; val ps = params(); props.add(Triple(null, key, FuncExpr(ps, block().body, null))) }
                                    else -> props.add(Triple(null, key, if (eatP("=")) Assign("=", Ident(key), assign()) else Ident(key)))   // shorthand / pattern default
                                }
                            }
                            if (!eatP(",")) break
                        }
                        expectP("}")
                        return ObjLit(props)
                    }
                }
            }
            throw JsUnsupported("unexpected '${k.text}'")
        }

        fun template(raw: String): Node {
            val parts = ArrayList<String>(); val exprs = ArrayList<Node>()
            val sb = StringBuilder(); var i = 0
            while (i < raw.length) {
                if (raw[i] == '\\' && i + 1 < raw.length) { sb.append(escape(raw[i + 1])); i += 2 }
                else if (raw.startsWith("\${", i)) {
                    var depth = 1; var j = i + 2
                    while (j < raw.length && depth > 0) { if (raw[j] == '{') depth++ else if (raw[j] == '}') depth--; j++ }
                    parts.add(sb.toString()); sb.clear()
                    exprs.add(Parser(lex(raw.substring(i + 2, j - 1))).expr())
                    i = j
                } else { sb.append(raw[i]); i++ }
            }
            parts.add(sb.toString())
            return Template(parts, exprs)
        }
    }

    // ── interpreter ─────────────────────────────────────────────────────────────
    class Env(val parent: Env?) {
        val vars = HashMap<String, Any?>()
        fun find(n: String): Env? { var e: Env? = this; while (e != null) { if (e.vars.containsKey(n)) return e; e = e.parent }; return null }
    }

    class Script internal constructor(internal val interp: Interp) {
        /** Calls a function the script defined (init, update …). */
        fun call(name: String, vararg args: Any?): Any? = interp.callGlobal(name, args.toList())
        fun hasFunction(name: String) = interp.global.vars[name] is Func
        /** The `scriptProperties` object: name → current value (mutable). */
        fun properties(): MutableMap<String, Any?>? = (interp.global.vars["scriptProperties"] as? JsObj)?.map
        fun setNow(c: Calendar) { interp.now = c }
        /** Makes a host object / value available to the script under [name]. */
        fun define(name: String, value: Any?) { interp.global.vars[name] = value }
    }

    class Interp {
        val global = Env(null)
        var now: Calendar = Calendar.getInstance()
        private var steps = 0
        private val stringProto = HashMap<String, Native>()

        init { installGlobals() }

        private fun tick() { if (++steps > 600_000) throw JsUnsupported("script runs too long") }

        fun run(body: List<Node>, env: Env) {
            for (n in body) if (n is FuncDecl) env.vars[n.name] = Func(n.fn.params, n.fn.body, n.fn.expr, env)
            for (n in body) exec(n, env)
        }

        fun callGlobal(name: String, args: List<Any?>): Any? {
            steps = 0
            val f = global.vars[name] as? Func ?: throw JsUnsupported("no function $name")
            return callFunc(f, Undefined, args)
        }

        fun callFunc(f: Func, self: Any?, args: List<Any?>): Any? {
            val env = Env(f.env ?: global)
            env.vars["this"] = self
            f.params.forEachIndexed { i, (name, def) ->
                env.vars[name] = if (i < args.size && args[i] !== Undefined) args[i] else if (def != null) eval(def, env) else Undefined
            }
            if (f.expr != null) return eval(f.expr, env)
            try { run(f.body, env) } catch (r: ReturnSignal) { return r.value }
            return Undefined
        }

        fun callValue(f: Any?, self: Any?, args: List<Any?>): Any? = when (f) {
            is Func -> callFunc(f, self, args)
            is Native -> f.fn(args)
            is JsObj -> (f.map["__call__"] as? Native)?.fn?.invoke(args) ?: throw JsUnsupported("not a function")   // Number(...)
            else -> throw JsUnsupported("not a function")
        }

        fun exec(n: Node, env: Env) {
            tick()
            when (n) {
                is ExprStmt -> eval(n.e, env)
                is VarDecl -> for ((target, init) in n.decls) {
                    val v = if (init != null) eval(init, env) else Undefined
                    if (target is Ident) env.vars[target.name] = if (init != null) v else (env.vars[target.name] ?: Undefined)
                    else destructure(target, v, env)
                }
                is FuncDecl -> env.vars[n.name] = Func(n.fn.params, n.fn.body, n.fn.expr, env)
                is If -> if (truthy(eval(n.c, env))) exec(n.a, env) else if (n.b != null) exec(n.b, env)
                is Block -> for (s in n.body) exec(s, env)
                is Return -> throw ReturnSignal(if (n.e == null) Undefined else eval(n.e, env))
                is Break -> throw BreakSignal
                is Continue -> throw ContinueSignal
                is Throw -> throw ThrowSignal(eval(n.e, env))
                is For -> {
                    n.init?.let { exec(it, env) }
                    while (n.cond == null || truthy(eval(n.cond, env))) {
                        try { exec(n.body, env) } catch (_: ContinueSignal) { } catch (_: BreakSignal) { break }
                        n.step?.let { eval(it, env) }; tick()
                    }
                }
                is ForIn -> {
                    val src = eval(n.src, env)
                    val items: List<Any?> = if (n.of) when (src) {
                        is JsArr -> src.list.toList(); is String -> src.map { it.toString() }
                        else -> throw JsUnsupported("for…of over this value")
                    } else when (src) {
                        is JsObj -> src.map.keys.toList(); is JsArr -> src.list.indices.map { it.toString() }
                        else -> emptyList()
                    }
                    for (it in items) {
                        env.vars[(n.target as Ident).name] = it
                        try { exec(n.body, env) } catch (_: ContinueSignal) { } catch (_: BreakSignal) { break }
                        tick()
                    }
                }
                is While -> {
                    var first = n.doWhile
                    while (first || truthy(eval(n.c, env))) {
                        first = false
                        try { exec(n.body, env) } catch (_: ContinueSignal) { } catch (_: BreakSignal) { break }
                        tick()
                    }
                }
                is Switch -> {
                    val d = eval(n.d, env)
                    var matched = -1
                    for ((i, c) in n.cases.withIndex()) if (c.first != null && strictEq(d, eval(c.first!!, env))) { matched = i; break }
                    if (matched < 0) matched = n.cases.indexOfFirst { it.first == null }
                    if (matched >= 0) try {
                        for (i in matched until n.cases.size) for (s in n.cases[i].second) exec(s, env)
                    } catch (_: BreakSignal) { }
                }
                is Try -> {
                    try {
                        try { exec(n.body, env) }
                        catch (t: ThrowSignal) { if (n.handler == null) throw t; n.param?.let { env.vars[it] = t.value }; exec(n.handler, env) }
                        catch (u: JsUnsupported) { throw u }
                        catch (e: ReturnSignal) { throw e } catch (e: BreakSignal) { throw e } catch (e: ContinueSignal) { throw e }
                        catch (e: RuntimeException) { if (n.handler == null) throw e; n.param?.let { env.vars[it] = jsError(e.message) }; exec(n.handler, env) }
                    } finally { n.fin?.let { exec(it, env) } }
                }
                else -> eval(n, env)
            }
        }

        private fun jsError(msg: String?) = JsObj(linkedMapOf("message" to (msg ?: ""), "name" to "Error"))

        private fun destructure(pattern: Node, v: Any?, env: Env) {
            when (pattern) {
                is ObjLit -> for ((_, key, value) in pattern.props) {
                    val name = key ?: continue
                    val got = getMember(v, name)
                    when (value) {
                        is Ident -> env.vars[value.name] = got
                        is Assign -> env.vars[(value.target as Ident).name] = if (got === Undefined) eval(value.value, env) else got
                        else -> destructure(value, got, env)
                    }
                }
                is ArrLit -> pattern.items.forEachIndexed { i, item ->
                    val got = getMember(v, i.toDouble())
                    if (item is Ident) env.vars[item.name] = got else if (item is Assign) env.vars[(item.target as Ident).name] = if (got === Undefined) eval(item.value, env) else got
                }
                else -> throw JsUnsupported("destructuring pattern")
            }
        }

        fun eval(n: Node, env: Env): Any? {
            tick()
            return when (n) {
                is Lit -> n.v
                is Ident -> lookup(n.name, env)
                is Template -> { val sb = StringBuilder(n.parts[0]); n.exprs.forEachIndexed { i, e -> sb.append(jsStr(eval(e, env))).append(n.parts[i + 1]) }; sb.toString() }
                is ArrLit -> JsArr(ArrayList<Any?>().also { out -> for (i in n.items) if (i is Spread) out.addAll(iterate(eval(i.e, env))) else out.add(eval(i, env)) })
                is ObjLit -> JsObj().also { o ->
                    for ((ke, key, value) in n.props) {
                        if (value is Spread) { (eval(value.e, env) as? JsObj)?.let { o.map.putAll(it.map) }; continue }
                        val name = key ?: jsStr(eval(ke!!, env))
                        o.map[name] = if (value is FuncExpr) Func(value.params, value.body, value.expr, env) else eval(value, env)
                    }
                }
                is FuncExpr -> Func(n.params, n.body, n.expr, env)
                is Member -> {
                    val o = eval(n.obj, env)
                    if (n.optional && (o == null || o === Undefined)) Undefined
                    else getMember(o, if (n.computed) eval(n.prop, env) else (n.prop as Lit).v)
                }
                is Unary -> when (n.op) {
                    "!" -> !truthy(eval(n.e, env))
                    "-" -> -toNum(eval(n.e, env))
                    "+" -> toNum(eval(n.e, env))
                    "~" -> (toNum(eval(n.e, env)).toLong().toInt().inv()).toDouble()
                    "void" -> { eval(n.e, env); Undefined }
                    else -> {
                        val v = if (n.e is Ident && env.find(n.e.name) == null && !global.vars.containsKey(n.e.name)) Undefined else eval(n.e, env)
                        when (v) { Undefined -> "undefined"; null -> "object"; is Double -> "number"; is String -> "string"; is Boolean -> "boolean"; is Func, is Native -> "function"; else -> "object" }
                    }
                }
                is Bin -> binary(n, env)
                is Cond -> if (truthy(eval(n.c, env))) eval(n.a, env) else eval(n.b, env)
                is Assign -> assign(n, env)
                is Update -> {
                    val old = toNum(eval(n.target, env)); val nv = if (n.op == "++") old + 1 else old - 1
                    store(n.target, nv, env); if (n.prefix) nv else old
                }
                is New -> construct(n, env)
                is Call -> call(n, env)
                else -> { exec(n, env); Undefined }
            }
        }

        private fun iterate(v: Any?): List<Any?> = when (v) {
            is JsArr -> v.list.toList(); is String -> v.map { it.toString() }; is JsVec -> v.v.toList()
            else -> throw JsUnsupported("spread of this value")
        }

        private fun lookup(name: String, env: Env): Any? {
            env.find(name)?.let { return it.vars[name] }
            if (global.vars.containsKey(name)) return global.vars[name]
            throw JsUnsupported("unknown name '$name'")
        }

        private fun construct(n: New, env: Env): Any? {
            val callee = n.callee
            val name = (callee as? Ident)?.name ?: throw JsUnsupported("new on this")
            val a = n.args.map { eval(it, env) }
            return when (name) {
                "Date" -> {
                    val c = now.clone() as Calendar
                    if (a.size == 1 && a[0] is Double) c.timeInMillis = (a[0] as Double).toLong()
                    else if (a.size >= 3) c.set(toNum(a[0]).toInt(), toNum(a[1]).toInt(), toNum(a[2]).toInt(), toNum(a.getOrElse(3) { 0.0 }).toInt(), toNum(a.getOrElse(4) { 0.0 }).toInt(), toNum(a.getOrElse(5) { 0.0 }).toInt())
                    JsDate(c)
                }
                "Vec2", "Vec3", "Vec4" -> makeVec(name[3] - '0', a)
                "Array" -> JsArr(MutableList(if (a.size == 1 && a[0] is Double) toNum(a[0]).toInt() else 0) { Undefined })
                "Object" -> JsObj()
                "Error" -> jsError(a.getOrNull(0)?.let { jsStr(it) })
                else -> {
                    val f = env.find(name)?.vars?.get(name) as? Func ?: throw JsUnsupported("new $name")
                    val self = JsObj(); callFunc(f, self, a); self
                }
            }
        }

        fun makeVec(n: Int, a: List<Any?>): JsVec {
            val d = DoubleArray(n)
            val first = a.getOrNull(0)
            when {
                first is JsVec -> for (i in 0 until n) d[i] = first.v.getOrElse(i) { if (i == 3) 1.0 else 0.0 }
                first is String -> { val p = first.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }; for (i in 0 until n) d[i] = p.getOrElse(i) { p.lastOrNull() ?: 0.0 } }
                a.size == 1 && first is Double -> d.fill(first)
                else -> for (i in 0 until n) d[i] = if (i < a.size) toNum(a[i]) else 0.0
            }
            return JsVec(d)
        }

        private fun assign(n: Assign, env: Env): Any? {
            val v = if (n.op == "=") eval(n.value, env) else {
                val cur = eval(n.target, env); val rhs = eval(n.value, env)
                arith(n.op.dropLast(1), cur, rhs)
            }
            store(n.target, v, env); return v
        }

        private fun store(t: Node, v: Any?, env: Env) {
            when (t) {
                is Ident -> (env.find(t.name) ?: global).vars[t.name] = v
                is Member -> {
                    val o = eval(t.obj, env); val k = if (t.computed) eval(t.prop, env) else (t.prop as Lit).v
                    when (o) {
                        is JsObj -> o.map[jsStr(k)] = v
                        is JsArr -> { val i = toNum(k).toInt(); while (o.list.size <= i) o.list.add(Undefined); o.list[i] = v }
                        is JsHost -> o.set(jsStr(k), v)
                        is JsVec -> { val i = vecIndex(jsStr(k)); if (i in o.v.indices) o.v[i] = toNum(v) else throw JsUnsupported("vector component ${jsStr(k)}") }
                        else -> throw JsUnsupported("cannot assign to that")
                    }
                }
                else -> throw JsUnsupported("bad assignment")
            }
        }

        private fun arith(op: String, l: Any?, r: Any?): Any? = when (op) {
            "+" -> add(l, r)
            "-" -> if (l is JsVec) vecOp(l, r) { a, b -> a - b } else toNum(l) - toNum(r)
            "*" -> if (l is JsVec) vecOp(l, r) { a, b -> a * b } else toNum(l) * toNum(r)
            "/" -> if (l is JsVec) vecOp(l, r) { a, b -> a / b } else toNum(l) / toNum(r)
            "%" -> jsMod(toNum(l), toNum(r))
            "**" -> Math.pow(toNum(l), toNum(r))
            "&" -> (toNum(l).toLong().toInt() and toNum(r).toLong().toInt()).toDouble()
            "|" -> (toNum(l).toLong().toInt() or toNum(r).toLong().toInt()).toDouble()
            "^" -> (toNum(l).toLong().toInt() xor toNum(r).toLong().toInt()).toDouble()
            "<<" -> (toNum(l).toLong().toInt() shl (toNum(r).toInt() and 31)).toDouble()
            ">>" -> (toNum(l).toLong().toInt() shr (toNum(r).toInt() and 31)).toDouble()
            ">>>" -> ((toNum(l).toLong().toInt().toLong() and 0xffffffffL) ushr (toNum(r).toInt() and 31)).toDouble()
            else -> throw JsUnsupported("operator $op")
        }

        private fun vecOp(a: JsVec, b: Any?, f: (Double, Double) -> Double): JsVec =
            JsVec(DoubleArray(a.v.size) { i -> f(a.v[i], if (b is JsVec) b.v.getOrElse(i) { 0.0 } else toNum(b)) })

        private fun binary(n: Bin, env: Env): Any? {
            when (n.op) {
                "&&" -> { val l = eval(n.l, env); return if (!truthy(l)) l else eval(n.r, env) }
                "||" -> { val l = eval(n.l, env); return if (truthy(l)) l else eval(n.r, env) }
                "??" -> { val l = eval(n.l, env); return if (l == null || l === Undefined) eval(n.r, env) else l }
                "," -> { eval(n.l, env); return eval(n.r, env) }
            }
            val l = eval(n.l, env); val r = eval(n.r, env)
            return when (n.op) {
                "==" -> looseEq(l, r); "!=" -> !looseEq(l, r)
                "===" -> strictEq(l, r); "!==" -> !strictEq(l, r)
                "in" -> when (r) { is JsObj -> r.map.containsKey(jsStr(l)); is JsArr -> toNum(l).toInt() in r.list.indices; is JsHost -> r.has(jsStr(l)); else -> false }
                "<", ">", "<=", ">=" -> {
                    if (l is String && r is String) { val c = l.compareTo(r); when (n.op) { "<" -> c < 0; ">" -> c > 0; "<=" -> c <= 0; else -> c >= 0 } }
                    else { val a = toNum(l); val b = toNum(r); when (n.op) { "<" -> a < b; ">" -> a > b; "<=" -> a <= b; else -> a >= b } }
                }
                else -> arith(n.op, l, r)
            }
        }

        private fun call(n: Call, env: Env): Any? {
            val args = ArrayList<Any?>()
            for (a in n.args) if (a is Spread) args.addAll(iterate(eval(a.e, env))) else args.add(eval(a, env))
            val c = n.callee
            if (c is Member) {
                val target = eval(c.obj, env)
                if (c.optional && (target == null || target === Undefined)) return Undefined
                val key = jsStr(if (c.computed) eval(c.prop, env) else (c.prop as Lit).v)
                return method(target, key, args)
            }
            val f = eval(c, env)
            if (n.optional && (f == null || f === Undefined)) return Undefined
            return callValue(f, Undefined, args)
        }

        // ── built-in objects ────────────────────────────────────────────────────
        private fun installGlobals() {
            val g = global.vars
            g["NaN"] = Double.NaN; g["Infinity"] = Double.POSITIVE_INFINITY; g["undefined"] = Undefined
            g["Math"] = JsObj(linkedMapOf<String, Any?>(
                "PI" to Math.PI, "E" to Math.E,
                "floor" to Native { floor(num(it, 0)) }, "ceil" to Native { kotlin.math.ceil(num(it, 0)) },
                "abs" to Native { abs(num(it, 0)) }, "round" to Native { floor(num(it, 0) + 0.5) },
                "trunc" to Native { val x = num(it, 0); if (x < 0) kotlin.math.ceil(x) else floor(x) },
                "sign" to Native { Math.signum(num(it, 0)) },
                "min" to Native { a -> a.map { toNum(it) }.minOrNull() ?: Double.POSITIVE_INFINITY },
                "max" to Native { a -> a.map { toNum(it) }.maxOrNull() ?: Double.NEGATIVE_INFINITY },
                "pow" to Native { Math.pow(num(it, 0), num(it, 1)) }, "sqrt" to Native { sqrt(num(it, 0)) },
                "sin" to Native { Math.sin(num(it, 0)) }, "cos" to Native { Math.cos(num(it, 0)) }, "tan" to Native { Math.tan(num(it, 0)) },
                "asin" to Native { Math.asin(num(it, 0)) }, "acos" to Native { Math.acos(num(it, 0)) }, "atan" to Native { Math.atan(num(it, 0)) },
                "atan2" to Native { Math.atan2(num(it, 0), num(it, 1)) }, "exp" to Native { Math.exp(num(it, 0)) },
                "log" to Native { Math.log(num(it, 0)) }, "log2" to Native { Math.log(num(it, 0)) / Math.log(2.0) },
                "random" to Native { Math.random() }, "hypot" to Native { a -> sqrt(a.sumOf { toNum(it) * toNum(it) }) }
            ))
            g["Number"] = JsObj(linkedMapOf<String, Any?>(
                "isInteger" to Native { val x = it.getOrNull(0); x is Double && x == floor(x) && !x.isInfinite() },
                "isNaN" to Native { val x = it.getOrNull(0); x is Double && x.isNaN() },
                "MAX_VALUE" to Double.MAX_VALUE, "EPSILON" to Math.ulp(1.0),
                "__call__" to Native { toNum(it.getOrElse(0) { 0.0 }) }
            ))
            g["String"] = Native { jsStr(it.getOrElse(0) { "" }) }
            g["Boolean"] = Native { truthy(it.getOrElse(0) { false }) }
            g["parseInt"] = Native { a ->
                val s = jsStr(a.getOrElse(0) { "" }).trim(); val radix = if (a.size > 1) toNum(a[1]).toInt() else 10
                val m = Regex(if (radix == 16) "^[+-]?[0-9a-fA-F]+" else "^[+-]?[0-9]+").find(s)
                m?.value?.toLongOrNull(radix)?.toDouble() ?: Double.NaN
            }
            g["parseFloat"] = Native { a -> Regex("^[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?").find(jsStr(a.getOrElse(0) { "" }).trim())?.value?.toDoubleOrNull() ?: Double.NaN }
            g["isNaN"] = Native { toNum(it.getOrElse(0) { Double.NaN }).isNaN() }
            g["isFinite"] = Native { val d = toNum(it.getOrElse(0) { Double.NaN }); !d.isNaN() && !d.isInfinite() }
            g["console"] = JsObj(linkedMapOf<String, Any?>("log" to Native { Undefined }, "warn" to Native { Undefined }, "error" to Native { Undefined }))
            g["Array"] = JsObj(linkedMapOf<String, Any?>("isArray" to Native { it.getOrNull(0) is JsArr },
                "from" to Native { a -> JsArr(iterate(a.getOrNull(0)).toMutableList()) }))
            g["Object"] = JsObj(linkedMapOf<String, Any?>(
                "keys" to Native { a -> JsArr(((a.getOrNull(0) as? JsObj)?.map?.keys?.toMutableList<Any?>()) ?: ArrayList()) },
                "values" to Native { a -> JsArr(((a.getOrNull(0) as? JsObj)?.map?.values?.toMutableList()) ?: ArrayList()) },
                "assign" to Native { a -> val t = a[0] as JsObj; a.drop(1).forEach { (it as? JsObj)?.let { s -> t.map.putAll(s.map) } }; t }
            ))
            g["Date"] = JsObj(linkedMapOf<String, Any?>("now" to Native { now.timeInMillis.toDouble() }))
            g["createScriptProperties"] = Native { PropsBuilder() }
            g["Vec2"] = JsObj(); g["Vec3"] = JsObj(); g["Vec4"] = JsObj()
            val mix = { a: Double, b: Double, t: Double -> a + (b - a) * t }
            g["WEMath"] = JsObj(linkedMapOf<String, Any?>(
                "mix" to Native { mix(num(it, 0), num(it, 1), num(it, 2)) }, "lerp" to Native { mix(num(it, 0), num(it, 1), num(it, 2)) },
                "smoothStep" to Native { val e0 = num(it, 0); val e1 = num(it, 1); val t = ((num(it, 2) - e0) / (e1 - e0)).coerceIn(0.0, 1.0); t * t * (3 - 2 * t) },
                "clamp" to Native { num(it, 0).coerceIn(num(it, 1), num(it, 2)) },
                "deg2rad" to Native { Math.toRadians(num(it, 0)) }, "rad2deg" to Native { Math.toDegrees(num(it, 0)) },
                "fract" to Native { val x = num(it, 0); x - floor(x) }
            ))
            g["WEColor"] = JsObj(linkedMapOf<String, Any?>(
                "normalizeColor" to Native { a -> val v = makeVec(3, a); JsVec(DoubleArray(3) { v.v[it] / 255.0 }) },
                "expandColor" to Native { a -> val v = makeVec(3, a); JsVec(DoubleArray(3) { v.v[it] * 255.0 }) },
                "rgb2hsv" to Native { a -> rgb2hsv(makeVec(3, a)) }, "hsv2rgb" to Native { a -> hsv2rgb(makeVec(3, a)) }
            ))
            g["shared"] = JsObj()
        }

        private fun num(a: List<Any?>, i: Int) = if (i < a.size) toNum(a[i]) else Double.NaN

        private fun rgb2hsv(c: JsVec): JsVec {
            val r = c.v[0]; val g = c.v[1]; val b = c.v[2]
            val mx = maxOf(r, g, b); val mn = minOf(r, g, b); val d = mx - mn
            val h = if (d == 0.0) 0.0 else when (mx) { r -> ((g - b) / d + 6) % 6; g -> (b - r) / d + 2; else -> (r - g) / d + 4 } / 6.0
            return JsVec(doubleArrayOf(h, if (mx == 0.0) 0.0 else d / mx, mx))
        }

        private fun hsv2rgb(c: JsVec): JsVec {
            val h = c.v[0] * 6.0; val s = c.v[1]; val v = c.v[2]
            val i = floor(h).toInt(); val f = h - i
            val p = v * (1 - s); val q = v * (1 - s * f); val t = v * (1 - s * (1 - f))
            return when (i % 6) { 0 -> vec(v, t, p); 1 -> vec(q, v, p); 2 -> vec(p, v, t); 3 -> vec(p, q, v); 4 -> vec(t, p, v); else -> vec(v, p, q) }
        }

        private fun vecIndex(k: String) = when (k) { "x", "r" -> 0; "y", "g" -> 1; "z", "b" -> 2; "w", "a" -> 3; else -> -1 }

        private fun getMember(o: Any?, k: Any?): Any? = when (o) {
            is JsObj -> { val key = jsStr(k); if (o.map.containsKey(key)) o.map[key] else Undefined }
            is JsHost -> o.get(jsStr(k))
            is JsArr -> if (k == "length") o.list.size.toDouble() else o.list.getOrElse(toNum(k).toInt()) { Undefined }
            is String -> if (k == "length") o.length.toDouble() else o.getOrNull(toNum(k).toInt())?.toString() ?: Undefined
            is JsVec -> { val i = vecIndex(jsStr(k)); if (i in o.v.indices) o.v[i] else if (k == "length") o.v.size.toDouble() else Undefined }
            Undefined, null -> throw JsUnsupported("reading '${jsStr(k)}' of ${jsStr(o)}")
            else -> Undefined
        }

        fun method(t: Any?, name: String, a: List<Any?>): Any? {
            fun n(i: Int, def: Double = 0.0) = if (i < a.size && a[i] !== Undefined) toNum(a[i]) else def
            when (t) {
                is PropsBuilder -> {
                    if (name == "finish") return t.props
                    val o = a.getOrNull(0) as? JsObj ?: throw JsUnsupported("bad property definition")
                    val nm = jsStr(o.map["name"])
                    val def = if (o.map.containsKey("value")) o.map["value"] else ((o.map["options"] as? JsArr)?.list?.firstOrNull() as? JsObj)?.map?.get("value")
                    t.props.map[nm] = def ?: Undefined
                    return t
                }
                is JsObj -> {
                    val f = t.map[name]
                    if (f is Func || f is Native) return callValue(f, t, a)
                    if (name == "hasOwnProperty") return t.map.containsKey(jsStr(a.getOrNull(0)))
                    if (name == "toString") return "[object Object]"
                    throw JsUnsupported("$name is not a function")
                }
                is JsHost -> { val f = t.get(name); if (f is Func || f is Native) return callValue(f, t, a); throw JsUnsupported("$name is not a function") }
                is JsDate -> return dateMethod(t.cal, name, a)
                is JsVec -> return vecMethod(t, name, a)
                is Double -> return when (name) {
                    "toString" -> if (a.isNotEmpty()) java.lang.Long.toString(t.toLong(), n(0).toInt()) else jsStr(t)
                    "toFixed" -> java.math.BigDecimal(t).setScale(n(0).toInt(), java.math.RoundingMode.HALF_UP).toPlainString()
                    "valueOf" -> t
                    else -> throw JsUnsupported("Number.$name")
                }
                is JsArr -> return arrayMethod(t, name, a)
                is String -> return stringMethod(t, name, a)
                is Func, is Native -> if (name == "call") return callValue(t, a.getOrNull(0), a.drop(1)) else if (name == "apply") return callValue(t, a.getOrNull(0), (a.getOrNull(1) as? JsArr)?.list ?: emptyList())
            }
            throw JsUnsupported("$name() on ${t?.javaClass?.simpleName}")
        }

        private fun vecMethod(v: JsVec, name: String, a: List<Any?>): Any? {
            val d = v.v
            fun other(i: Int) = a.getOrNull(i) as? JsVec ?: throw JsUnsupported("vector expected")
            return when (name) {
                "add" -> vecOp(v, a.getOrNull(0)) { x, y -> x + y }
                "subtract" -> vecOp(v, a.getOrNull(0)) { x, y -> x - y }
                "multiply" -> vecOp(v, a.getOrNull(0)) { x, y -> x * y }
                "divide" -> vecOp(v, a.getOrNull(0)) { x, y -> x / y }
                "length" -> sqrt(d.sumOf { it * it })
                "lengthSqr" -> d.sumOf { it * it }
                "normalize" -> { val l = sqrt(d.sumOf { it * it }); JsVec(DoubleArray(d.size) { if (l == 0.0) 0.0 else d[it] / l }) }
                "dot" -> { val o = other(0); d.indices.sumOf { d[it] * o.v.getOrElse(it) { 0.0 } } }
                "cross" -> { val o = other(0); vec(d[1] * o.v[2] - d[2] * o.v[1], d[2] * o.v[0] - d[0] * o.v[2], d[0] * o.v[1] - d[1] * o.v[0]) }
                "copy" -> JsVec(d.copyOf())
                "min" -> vecOp(v, a.getOrNull(0)) { x, y -> minOf(x, y) }
                "max" -> vecOp(v, a.getOrNull(0)) { x, y -> maxOf(x, y) }
                "mix" -> { val o = other(0); val t = toNum(a.getOrNull(1)); JsVec(DoubleArray(d.size) { d[it] + (o.v.getOrElse(it) { 0.0 } - d[it]) * t }) }
                "toString" -> d.joinToString(" ") { jsStr(it) }
                else -> throw JsUnsupported("Vec.$name")
            }
        }

        private fun dateMethod(c: Calendar, name: String, a: List<Any?>): Any? {
            fun two(x: Int) = "%02d".format(x)
            fun h12() = (c.get(Calendar.HOUR) .let { if (it == 0) 12 else it })
            val months = arrayOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
            val days = arrayOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
            fun optionsOf(i: Int) = a.getOrNull(i) as? JsObj
            return when (name) {
                "getHours", "getUTCHours" -> c.get(Calendar.HOUR_OF_DAY).toDouble()
                "getMinutes", "getUTCMinutes" -> c.get(Calendar.MINUTE).toDouble()
                "getSeconds", "getUTCSeconds" -> c.get(Calendar.SECOND).toDouble()
                "getMilliseconds" -> c.get(Calendar.MILLISECOND).toDouble()
                "getDay", "getUTCDay" -> (c.get(Calendar.DAY_OF_WEEK) - 1).toDouble()
                "getDate", "getUTCDate" -> c.get(Calendar.DAY_OF_MONTH).toDouble()
                "getMonth", "getUTCMonth" -> c.get(Calendar.MONTH).toDouble()
                "getFullYear", "getUTCFullYear" -> c.get(Calendar.YEAR).toDouble()
                "getTime", "valueOf" -> c.timeInMillis.toDouble()
                "getTimezoneOffset" -> (-(c.get(Calendar.ZONE_OFFSET) + c.get(Calendar.DST_OFFSET)) / 60000).toDouble()
                "toLocaleTimeString" -> {
                    val o = optionsOf(1); val h12 = (o?.map?.get("hour12") as? Boolean) ?: true
                    val showSec = o == null || o.map["second"] != null || (o.map["hour"] == null && o.map["minute"] == null)
                    val hh = if (h12) h12().toString() else two(c.get(Calendar.HOUR_OF_DAY))
                    hh + ":" + two(c.get(Calendar.MINUTE)) + (if (showSec) ":" + two(c.get(Calendar.SECOND)) else "") + (if (h12) (if (c.get(Calendar.HOUR_OF_DAY) < 12) " AM" else " PM") else "")
                }
                "toLocaleDateString" -> {
                    val o = optionsOf(1)
                    if (o == null) "${c.get(Calendar.MONTH) + 1}/${c.get(Calendar.DAY_OF_MONTH)}/${c.get(Calendar.YEAR)}" else {
                        val parts = ArrayList<String>()
                        (o.map["weekday"] as? String)?.let { parts.add(if (it == "long") days[c.get(Calendar.DAY_OF_WEEK) - 1] else days[c.get(Calendar.DAY_OF_WEEK) - 1].take(3)) }
                        val mo = o.map["month"] as? String
                        val md = if (mo == "long") months[c.get(Calendar.MONTH)] else if (mo == "short") months[c.get(Calendar.MONTH)].take(3) else null
                        val day = if (o.map["day"] != null) c.get(Calendar.DAY_OF_MONTH).toString() else null
                        val date = listOfNotNull(md, day).joinToString(" ")
                        val year = if (o.map["year"] != null) c.get(Calendar.YEAR).toString() else null
                        parts.add(listOfNotNull(date.ifBlank { null }, year).joinToString(", "))
                        parts.filter { it.isNotBlank() }.joinToString(", ")
                    }
                }
                "toLocaleString" -> "${c.get(Calendar.MONTH) + 1}/${c.get(Calendar.DAY_OF_MONTH)}/${c.get(Calendar.YEAR)}, ${h12()}:${two(c.get(Calendar.MINUTE))}:${two(c.get(Calendar.SECOND))} ${if (c.get(Calendar.HOUR_OF_DAY) < 12) "AM" else "PM"}"
                "toISOString" -> "%04d-%02d-%02dT%02d:%02d:%02d.%03dZ".format(c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE), c.get(Calendar.SECOND), c.get(Calendar.MILLISECOND))
                else -> throw JsUnsupported("Date.$name")
            }
        }

        private fun <T> sliceList(l: List<T>, a: List<Any?>): MutableList<T> {
            val n = l.size
            fun idx(v: Any?, def: Int): Int { if (v == null || v === Undefined) return def; val d = toNum(v).toInt(); return if (d < 0) maxOf(0, n + d) else minOf(d, n) }
            val s = idx(a.getOrNull(0), 0); val e = idx(a.getOrNull(1), n)
            return if (s >= e) ArrayList() else ArrayList(l.subList(s, e))
        }

        private fun arrayMethod(t: JsArr, name: String, a: List<Any?>): Any? {
            val l = t.list
            fun cb(i: Int, v: Any?, idx: Int) = callValue(a.getOrNull(0), Undefined, listOf(v, idx.toDouble(), t))
            return when (name) {
                "join" -> l.joinToString(if (a.isEmpty() || a[0] === Undefined) "," else jsStr(a[0])) { if (it == null || it === Undefined) "" else jsStr(it) }
                "push" -> { l.addAll(a); l.size.toDouble() }
                "pop" -> if (l.isEmpty()) Undefined else l.removeAt(l.size - 1)
                "shift" -> if (l.isEmpty()) Undefined else l.removeAt(0)
                "unshift" -> { l.addAll(0, a); l.size.toDouble() }
                "indexOf" -> l.indexOfFirst { strictEq(it, a.getOrNull(0)) }.toDouble()
                "includes" -> l.any { strictEq(it, a.getOrNull(0)) }
                "slice" -> JsArr(sliceList(l, a))
                "concat" -> JsArr(ArrayList(l).also { out -> a.forEach { if (it is JsArr) out.addAll(it.list) else out.add(it) } })
                "reverse" -> { l.reverse(); t }
                "splice" -> {
                    val st = toNum(a.getOrNull(0) ?: 0.0).toInt().let { if (it < 0) maxOf(0, l.size + it) else minOf(it, l.size) }
                    val cnt = if (a.size > 1) toNum(a[1]).toInt().coerceIn(0, l.size - st) else l.size - st
                    val removed = ArrayList(l.subList(st, st + cnt)); repeat(cnt) { l.removeAt(st) }
                    l.addAll(st, a.drop(2)); JsArr(removed)
                }
                "map" -> JsArr(l.mapIndexedTo(ArrayList()) { i, v -> cb(0, v, i) })
                "filter" -> JsArr(l.filterIndexedTo(ArrayList()) { i, v -> truthy(cb(0, v, i)) })
                "forEach" -> { l.forEachIndexed { i, v -> cb(0, v, i) }; Undefined }
                "find" -> l.withIndex().firstOrNull { truthy(cb(0, it.value, it.index)) }?.value ?: Undefined
                "findIndex" -> l.withIndex().firstOrNull { truthy(cb(0, it.value, it.index)) }?.index?.toDouble() ?: -1.0
                "some" -> l.withIndex().any { truthy(cb(0, it.value, it.index)) }
                "every" -> l.withIndex().all { truthy(cb(0, it.value, it.index)) }
                "reduce" -> {
                    var acc: Any?; var start = 0
                    if (a.size > 1) acc = a[1] else { if (l.isEmpty()) throw JsUnsupported("reduce of empty array"); acc = l[0]; start = 1 }
                    for (i in start until l.size) acc = callValue(a[0], Undefined, listOf(acc, l[i], i.toDouble(), t))
                    acc
                }
                "sort" -> {
                    val f = a.getOrNull(0)
                    val sorted = if (f == null || f === Undefined) l.sortedBy { jsStr(it) } else l.sortedWith { x, y -> toNum(callValue(f, Undefined, listOf(x, y))).let { if (it < 0) -1 else if (it > 0) 1 else 0 } }
                    l.clear(); l.addAll(sorted); t
                }
                "toString" -> jsStr(t)
                else -> throw JsUnsupported("Array.$name")
            }
        }

        private fun stringMethod(s: String, name: String, a: List<Any?>): Any? = when (name) {
            "slice" -> sliceList(s.toList(), a).joinToString("")
            "substring" -> {
                var st = (a.getOrNull(0)?.let { toNum(it).toInt() } ?: 0).coerceIn(0, s.length)
                var en = (a.getOrNull(1)?.takeIf { it !== Undefined }?.let { toNum(it).toInt() } ?: s.length).coerceIn(0, s.length)
                if (st > en) { val x = st; st = en; en = x }; s.substring(st, en)
            }
            "substr" -> { val st = toNum(a.getOrNull(0) ?: 0.0).toInt().let { if (it < 0) maxOf(0, s.length + it) else minOf(it, s.length) }
                val len = a.getOrNull(1)?.let { toNum(it).toInt() } ?: (s.length - st); s.substring(st, minOf(s.length, st + maxOf(0, len))) }
            "toUpperCase" -> s.uppercase(); "toLowerCase" -> s.lowercase(); "trim" -> s.trim(); "toString", "valueOf" -> s
            "padStart" -> s.padStart(toNum(a.getOrNull(0) ?: 0.0).toInt(), (a.getOrNull(1)?.let { jsStr(it) } ?: " ").firstOrNull() ?: ' ')
            "padEnd" -> s.padEnd(toNum(a.getOrNull(0) ?: 0.0).toInt(), (a.getOrNull(1)?.let { jsStr(it) } ?: " ").firstOrNull() ?: ' ')
            "indexOf" -> s.indexOf(jsStr(a.getOrNull(0))).toDouble()
            "lastIndexOf" -> s.lastIndexOf(jsStr(a.getOrNull(0))).toDouble()
            "includes" -> s.contains(jsStr(a.getOrNull(0)))
            "startsWith" -> s.startsWith(jsStr(a.getOrNull(0)))
            "endsWith" -> s.endsWith(jsStr(a.getOrNull(0)))
            "repeat" -> s.repeat(toNum(a.getOrNull(0) ?: 0.0).toInt().coerceAtLeast(0))
            "charAt" -> s.getOrNull(toNum(a.getOrNull(0) ?: 0.0).toInt())?.toString() ?: ""
            "charCodeAt" -> s.getOrNull(toNum(a.getOrNull(0) ?: 0.0).toInt())?.code?.toDouble() ?: Double.NaN
            "split" -> JsArr(((a.getOrNull(0)?.takeIf { it !== Undefined }?.let { jsStr(it) })?.let { sep -> if (sep.isEmpty()) s.map { it.toString() } else s.split(sep) } ?: listOf(s)).toMutableList<Any?>())
            "replace" -> s.replaceFirst(jsStr(a.getOrNull(0)), jsStr(a.getOrNull(1)))
            "replaceAll" -> s.replace(jsStr(a.getOrNull(0)), jsStr(a.getOrNull(1)))
            "concat" -> s + a.joinToString("") { jsStr(it) }
            "toLocaleUpperCase" -> s.uppercase(Locale.ROOT)
            else -> throw JsUnsupported("String.$name")
        }
    }

    // ── value semantics ─────────────────────────────────────────────────────────
    fun truthy(v: Any?): Boolean = when (v) {
        null, Undefined -> false
        is Boolean -> v
        is Double -> v != 0.0 && !v.isNaN()
        is String -> v.isNotEmpty()
        else -> true
    }

    fun toNum(v: Any?): Double = when (v) {
        is Double -> v
        is Boolean -> if (v) 1.0 else 0.0
        null -> 0.0
        is String -> if (v.isBlank()) 0.0 else v.trim().toDoubleOrNull() ?: Double.NaN
        is JsArr -> if (v.list.isEmpty()) 0.0 else if (v.list.size == 1) toNum(v.list[0]) else Double.NaN
        else -> Double.NaN
    }

    fun jsStr(v: Any?): String = when (v) {
        null -> "null"
        Undefined -> "undefined"
        is Double -> if (v.isNaN()) "NaN" else if (v.isInfinite()) (if (v > 0) "Infinity" else "-Infinity")
            else if (v == floor(v) && abs(v) < 1e15) v.toLong().toString() else v.toString().removeSuffix(".0")
        is Boolean -> v.toString()
        is String -> v
        is JsArr -> v.list.joinToString(",") { if (it == null || it === Undefined) "" else jsStr(it) }
        is JsVec -> v.v.joinToString(" ") { jsStr(it) }
        is JsObj, is JsHost -> "[object Object]"
        else -> v.toString()
    }

    private fun add(a: Any?, b: Any?): Any? = when {
        a is JsVec && b is JsVec -> JsVec(DoubleArray(a.v.size) { a.v[it] + b.v.getOrElse(it) { 0.0 } })
        a is String || b is String || a is JsArr || b is JsArr || a is JsObj || b is JsObj || a is JsVec || b is JsVec -> jsStr(a) + jsStr(b)
        else -> toNum(a) + toNum(b)
    }

    private fun jsMod(a: Double, b: Double): Double = if (b == 0.0) Double.NaN else a % b

    private fun strictEq(a: Any?, b: Any?): Boolean = when {
        a is Double && b is Double -> a == b
        a is String && b is String -> a == b
        a is Boolean && b is Boolean -> a == b
        else -> a === b
    }

    private fun looseEq(a: Any?, b: Any?): Boolean {
        val an = a == null || a === Undefined; val bn = b == null || b === Undefined
        if (an || bn) return an && bn
        if (a is String && b is String) return a == b
        if (a is JsObj || b is JsObj || a is JsDate || b is JsDate || a is JsVec || b is JsVec) return a === b
        if (a is JsArr && b is String) return jsStr(a) == b
        if (b is JsArr && a is String) return jsStr(b) == a
        return toNum(a) == toNum(b)
    }

    /** Parses and runs the top level of [source] (defines variables and functions). Throws [JsUnsupported]. */
    fun compile(source: String, now: Calendar = Calendar.getInstance(), setup: (Script) -> Unit = {}): Script {
        val program = Parser(lex(source)).program()
        val interp = Interp()
        interp.now = now
        val script = Script(interp)
        setup(script)                                                     // host objects must exist before the top level runs
        interp.run(program, interp.global)
        return script
    }

    fun stringify(v: Any?): String = jsStr(v)

    /** JSON value (scene override / user property) → JS value. "x y z" strings stay strings: scripts parse them. */
    fun fromJson(v: Any?): Any? = when (v) {
        is Number -> v.toDouble()
        is Boolean, is String -> v
        else -> Undefined
    }

    /** JS value → JSON-ish value for the engine (vectors become "x y z"). */
    fun toJson(v: Any?): Any? = when (v) {
        is Double -> if (v.isNaN()) null else v
        is Boolean, is String -> v
        is JsVec -> v.v.joinToString(" ") { jsStr(it) }
        else -> null
    }
}
