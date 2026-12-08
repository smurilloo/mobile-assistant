package com.mobileassistant.agent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Chess analysis: Lichess puzzles (by id or URL) and any FEN position.
 * Top moves come from Stockfish 19 at full strength running ON the phone (bundled as libstockfish.so);
 * if it cannot run (e.g. a non-arm64 phone), from the Lichess cloud evaluation with Stockfish Online as fallback.
 */
public final class ChessTools {

    private static volatile String engineDir;

    /** Called once with the app context so the bundled engine can be found. */
    public static void init(android.content.Context c) { engineDir = c.getApplicationInfo().nativeLibraryDir; }

    /** One principal variation reported by the engine. Scores are from White's point of view. */
    static final class Pv {
        int depth; Integer cp, mate; String[] moves;
    }

    /**
     * Runs the bundled Stockfish (full strength, no Elo limit) on the position for 'seconds', with MultiPV=top,
     * using all CPU cores. Returns the lines of the deepest fully searched iteration, or null if the engine can't run.
     */
    static List<Pv> stockfish(String fen, int top, int seconds, int[] depthOut) {
        if (engineDir == null) return null;
        java.io.File exe = new java.io.File(engineDir, "libstockfish.so");
        if (!exe.exists()) return null;
        Process p = null;
        try {
            p = new ProcessBuilder(exe.getAbsolutePath()).redirectErrorStream(true).start();
            java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()));
            java.io.Writer w = new java.io.OutputStreamWriter(p.getOutputStream());
            int threads = Math.max(1, Runtime.getRuntime().availableProcessors());
            w.write("uci\nsetoption name Threads value " + threads + "\nsetoption name Hash value 256\n"
                    + "setoption name MultiPV value " + top + "\nisready\n");
            w.flush();
            long deadline = System.currentTimeMillis() + 20000;
            String l;
            while ((l = in.readLine()) != null && !l.startsWith("readyok"))
                if (System.currentTimeMillis() > deadline) return null;
            if (l == null) return null;
            boolean whiteToMove = new Board(fen).whiteToMove;
            w.write("ucinewgame\nposition fen " + fen + "\ngo movetime " + (seconds * 1000L) + "\n");
            w.flush();
            java.util.Map<Integer, Pv> cur = new java.util.TreeMap<>();
            List<Pv> done = null;
            int curDepth = 0, doneDepth = 0;
            Pattern info = Pattern.compile("\\bdepth (\\d+).*?\\bmultipv (\\d+).*?\\bscore (cp|mate) (-?\\d+)(?: (?:lower|upper)bound)?.*?\\bpv (.+)$");
            while ((l = in.readLine()) != null) {
                if (l.startsWith("bestmove")) break;
                if (!l.startsWith("info") || l.contains("upperbound") || l.contains("lowerbound")) continue;
                Matcher m = info.matcher(l);
                if (!m.find()) continue;
                int d = Integer.parseInt(m.group(1)), k = Integer.parseInt(m.group(2));
                if (d > curDepth) {
                    // A new iteration began: the previous one is complete if it had all its lines.
                    if (cur.size() >= Math.min(top, 1) && curDepth > 0) { done = new ArrayList<>(cur.values()); doneDepth = curDepth; }
                    cur.clear();
                    curDepth = d;
                }
                Pv pv = new Pv();
                pv.depth = d;
                int v = Integer.parseInt(m.group(4));
                if (!whiteToMove) v = -v;
                if (m.group(3).equals("cp")) pv.cp = v; else pv.mate = v;
                pv.moves = m.group(5).trim().split(" ");
                cur.put(k, pv);
            }
            // The last iteration counts if it produced at least as many lines as the previous complete one.
            if (!cur.isEmpty() && (done == null || cur.size() >= done.size())) { done = new ArrayList<>(cur.values()); doneDepth = curDepth; }
            if (depthOut != null) depthOut[0] = doneDepth;
            return done;
        } catch (Exception e) {
            return null;
        } finally {
            if (p != null) p.destroy();
        }
    }

    /** Minimal board able to apply UCI moves (castling, en passant, promotion) and print SAN-like moves. */
    static final class Board {
        final char[] sq = new char[64]; // index = rank*8 + file, rank 0 = "1"
        boolean whiteToMove;
        String castling = "-", ep = "-";
        int halfmove, fullmove = 1;

        Board(String fen) {
            String[] p = fen.trim().split("\\s+");
            int r = 7, f = 0;
            for (char c : p[0].toCharArray()) {
                if (c == '/') { r--; f = 0; }
                else if (Character.isDigit(c)) { for (int i = 0; i < c - '0'; i++) sq[r * 8 + f++] = '.'; }
                else sq[r * 8 + f++] = c;
            }
            whiteToMove = p.length < 2 || p[1].equals("w");
            if (p.length > 2) castling = p[2];
            if (p.length > 3) ep = p[3];
            if (p.length > 4) halfmove = Integer.parseInt(p[4]);
            if (p.length > 5) fullmove = Integer.parseInt(p[5]);
        }

        static int idx(String s) { return (s.charAt(1) - '1') * 8 + (s.charAt(0) - 'a'); }
        static String name(int i) { return "" + (char) ('a' + i % 8) + (char) ('1' + i / 8); }

        String fen() {
            StringBuilder sb = new StringBuilder();
            for (int r = 7; r >= 0; r--) {
                int empty = 0;
                for (int f = 0; f < 8; f++) {
                    char c = sq[r * 8 + f];
                    if (c == '.') empty++;
                    else { if (empty > 0) { sb.append(empty); empty = 0; } sb.append(c); }
                }
                if (empty > 0) sb.append(empty);
                if (r > 0) sb.append('/');
            }
            return sb + " " + (whiteToMove ? "w" : "b") + " " + (castling.isEmpty() ? "-" : castling) + " " + ep
                    + " " + halfmove + " " + fullmove;
        }

        /** Converts a UCI move to approximate SAN (no check marks / disambiguation) for this position. */
        String san(String uci) {
            int from = idx(uci.substring(0, 2)), to = idx(uci.substring(2, 4));
            char pc = sq[from];
            char up = Character.toUpperCase(pc);
            if (up == 'K' && Math.abs(from % 8 - to % 8) >= 2 || up == 'K' && Character.toUpperCase(sq[to]) == 'R'
                    && Character.isUpperCase(sq[to]) == Character.isUpperCase(pc)) {
                return to % 8 > from % 8 ? "O-O" : "O-O-O";
            }
            boolean capture = sq[to] != '.' || (up == 'P' && from % 8 != to % 8);
            StringBuilder s = new StringBuilder();
            if (up == 'P') { if (capture) s.append((char) ('a' + from % 8)); }
            else s.append(up);
            if (capture) s.append('x');
            s.append(name(to));
            if (uci.length() > 4) s.append('=').append(Character.toUpperCase(uci.charAt(4)));
            return s.toString();
        }

        void apply(String uci) {
            int from = idx(uci.substring(0, 2)), to = idx(uci.substring(2, 4));
            char pc = sq[from];
            char up = Character.toUpperCase(pc);
            boolean white = Character.isUpperCase(pc);
            boolean capture = sq[to] != '.';
            // Castling: king moves two files, or "king takes own rook" (Lichess cloud notation e1h1).
            if (up == 'K' && (Math.abs(from % 8 - to % 8) >= 2
                    || (sq[to] != '.' && Character.toUpperCase(sq[to]) == 'R' && Character.isUpperCase(sq[to]) == white))) {
                int rank = from / 8;
                boolean kingSide = to % 8 > from % 8;
                int rookFrom = kingSide ? rank * 8 + 7 : rank * 8;
                for (int f = kingSide ? from % 8 + 1 : 0; f < (kingSide ? 8 : from % 8); f++) {
                    char c = sq[rank * 8 + f];
                    if (Character.toUpperCase(c) == 'R' && Character.isUpperCase(c) == white) { rookFrom = rank * 8 + f; if (kingSide) break; }
                }
                sq[from] = '.';
                sq[rookFrom] = '.';
                sq[rank * 8 + (kingSide ? 6 : 2)] = pc;
                sq[rank * 8 + (kingSide ? 5 : 3)] = white ? 'R' : 'r';
                capture = false;
            } else {
                if (up == 'P' && from % 8 != to % 8 && sq[to] == '.') { // en passant
                    sq[(from / 8) * 8 + to % 8] = '.';
                    capture = true;
                }
                sq[to] = uci.length() > 4 ? (white ? Character.toUpperCase(uci.charAt(4)) : Character.toLowerCase(uci.charAt(4))) : pc;
                sq[from] = '.';
            }
            ep = (up == 'P' && Math.abs(to - from) == 16) ? name((from + to) / 2) : "-";
            if (up == 'K') castling = castling.replaceAll(white ? "[KQ]" : "[kq]", "");
            if (from == 0 || to == 0) castling = castling.replace("Q", "");
            if (from == 7 || to == 7) castling = castling.replace("K", "");
            if (from == 56 || to == 56) castling = castling.replace("q", "");
            if (from == 63 || to == 63) castling = castling.replace("k", "");
            if (castling.isEmpty()) castling = "-";
            halfmove = (up == 'P' || capture) ? 0 : halfmove + 1;
            if (!whiteToMove) fullmove++;
            whiteToMove = !whiteToMove;
        }

        /** SAN line with move numbers, e.g. "23. Rxa8 Rxa8 24. Re8+". */
        String line(String[] ucis, int max) {
            Board b = new Board(fen());
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < ucis.length && i < max; i++) {
                if (b.whiteToMove) sb.append(b.fullmove).append(". ");
                else if (i == 0) sb.append(b.fullmove).append("... ");
                sb.append(b.san(ucis[i])).append(' ');
                b.apply(ucis[i]);
            }
            return sb.toString().trim();
        }
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("User-Agent", "MobileAssistant");
        try {
            int code = c.getResponseCode();
            String body = LlmClient.readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code >= 400) throw new Exception("HTTP " + code);
            return body;
        } finally {
            c.disconnect();
        }
    }

    /** Extracts a Lichess puzzle id from an id, a URL (lichess.org/training/XXXXX) or "Puzzle #XXXXX". */
    static String puzzleId(String s) {
        if (s == null) return null;
        s = s.trim();
        if (s.equalsIgnoreCase("daily")) return "daily";
        Matcher m = Pattern.compile("training/(?:[a-zA-Z]+/)?([A-Za-z0-9]{5})(?![A-Za-z0-9])").matcher(s);
        if (m.find()) return m.group(1);
        m = Pattern.compile("(?:^|puzzle\\s*#|#)([A-Za-z0-9]{5})$", Pattern.CASE_INSENSITIVE).matcher(s);
        return m.find() ? m.group(1) : null;
    }

    /**
     * Finds a puzzle id in screen text: "Puzzle #abc12" / "Problema #abc12" / "#abc12" near the word puzzle,
     * or a link lichess.org/training/abc12. Returns null if none.
     */
    static String findPuzzleIdInText(String text) {
        if (text == null) return null;
        Matcher m = Pattern.compile("(?i)(puzzle|puzle|problema|ejercicio|rompecabezas)[^#|]{0,20}\\|?\\s*#([A-Za-z0-9]{5})(?![A-Za-z0-9])").matcher(text);
        if (m.find()) return m.group(2);
        m = Pattern.compile("training/([A-Za-z0-9]{5})(?![A-Za-z0-9])").matcher(text);
        while (m.find()) if (!m.group(1).equalsIgnoreCase("daily") && !m.group(1).equalsIgnoreCase("dashb")) return m.group(1);
        int p = text.toLowerCase(Locale.ROOT).indexOf("puzzle");
        if (p >= 0) {
            m = Pattern.compile("#([A-Za-z0-9]{5})(?![A-Za-z0-9])").matcher(text.substring(p));
            if (m.find()) return m.group(1);
        }
        return null;
    }

    /** Extracts and validates "FEN: <placement> <w|b>" from a vision model answer. Returns a full FEN or null. */
    static String fenFromVision(String answer) {
        Matcher m = Pattern.compile("FEN:\\s*`?([pnbrqkPNBRQK1-8]+(?:/[pnbrqkPNBRQK1-8]+){7})(?:\\s+([wb]))?").matcher(answer);
        if (!m.find()) return null;
        String placement = m.group(1);
        for (String rank : placement.split("/")) {
            int n = 0;
            for (char ch : rank.toCharArray()) n += Character.isDigit(ch) ? ch - '0' : 1;
            if (n != 8) return null;
        }
        if (placement.chars().filter(ch -> ch == 'K').count() != 1 || placement.chars().filter(ch -> ch == 'k').count() != 1) return null;
        return placement + " " + (m.group(2) == null ? "w" : m.group(2)) + " - - 0 1";
    }

    static final String VISION_FEN_PROMPT =
            "This is a phone screenshot of a chess website or app. Find the chessboard.\n"
                    + "1) Orientation: are the WHITE pieces at the bottom or at the top?\n"
                    + "2) Side to move: look for text like 'Your turn', 'Find the best move for white/black', 'Tu turno', "
                    + "'Encuentra la mejor jugada para las blancas/negras'. If you play the side at the bottom, that side moves.\n"
                    + "3) Read the board square by square. Write ranks from 8 down to 1 (from White's point of view, files a..h), "
                    + "each as 8 symbols: K Q R B N P for white, k q r b n p for black, '.' for empty. "
                    + "Careful: bishops have a pointed mitre with a slit, queens a crown with several points; count pieces.\n"
                    + "4) Last line, exactly: FEN: <piece placement> <w or b>";

    public static String analyze(String puzzle, String fen, int movesPlayed, int top) throws Exception {
        return analyze(puzzle, fen, movesPlayed, top, 0);
    }

    /** seconds: engine thinking time on the phone (default 12, 3..60). */
    public static String analyze(String puzzle, String fen, int movesPlayed, int top, int seconds) throws Exception {
        top = Math.max(1, Math.min(top <= 0 ? 4 : top, 5));
        seconds = seconds <= 0 ? 12 : Math.max(3, Math.min(60, seconds));
        StringBuilder out = new StringBuilder();
        String[] solution = new String[0];
        if (puzzle != null && !puzzle.trim().isEmpty()) {
            String id = puzzleId(puzzle);
            if (id == null) return "ERROR: no Lichess puzzle id found in '" + puzzle + "'. Give the 5-character id, the URL or 'daily'.";
            JSONObject j = new JSONObject(get("https://lichess.org/api/puzzle/" + id));
            JSONObject p = j.getJSONObject("puzzle");
            fen = p.getString("fen");
            JSONArray sol = p.getJSONArray("solution");
            solution = new String[sol.length()];
            for (int i = 0; i < sol.length(); i++) solution[i] = sol.getString(i);
            Board start = new Board(fen);
            out.append("Lichess puzzle ").append(p.getString("id")).append(" (rating ").append(p.optInt("rating"))
                    .append(", temas: ").append(p.optJSONArray("themes")).append(")\n")
                    .append("Juegan ").append(start.whiteToMove ? "BLANCAS" : "NEGRAS").append(". FEN inicial: ").append(fen).append('\n')
                    .append("Solución oficial: ").append(start.line(solution, 20)).append("\n");
        }
        if (fen == null || fen.trim().isEmpty()) return "ERROR: give a Lichess puzzle (id/URL/'daily') or a FEN.";
        Board b = new Board(fen);
        if (movesPlayed > 0 && solution.length > 0) {
            for (int i = 0; i < movesPlayed && i < solution.length; i++) b.apply(solution[i]);
            out.append("Posición tras ").append(Math.min(movesPlayed, solution.length)).append(" jugadas de la solución: ")
                    .append(b.fen()).append('\n');
        }
        String pos = b.fen();
        out.append("\nMejores jugadas (").append(b.whiteToMove ? "blancas" : "negras").append(" mueven):\n");
        List<String> lines = new ArrayList<>();
        String source = "";
        int[] depth = new int[1];
        List<Pv> local = stockfish(pos, top, seconds, depth);
        if (local != null && !local.isEmpty()) {
            for (Pv pv : local) {
                String sc = pv.mate != null ? "mate en " + Math.abs(pv.mate) + (pv.mate > 0 ? " (blancas)" : " (negras)")
                        : String.format(Locale.US, "%+.2f", pv.cp / 100.0);
                lines.add(b.san(pv.moves[0]) + " (" + pv.moves[0] + ")  [" + sc + "]  línea: " + b.line(pv.moves, 10));
            }
            source = "Stockfish 19 a máxima fuerza en el teléfono (sin límite de Elo), profundidad " + depth[0]
                    + ", " + seconds + " s, " + Runtime.getRuntime().availableProcessors() + " hilos";
        }
        if (lines.isEmpty()) try {
            JSONObject e = new JSONObject(get("https://lichess.org/api/cloud-eval?multiPv=" + top + "&fen="
                    + URLEncoder.encode(pos, "UTF-8")));
            JSONArray pvs = e.getJSONArray("pvs");
            for (int i = 0; i < pvs.length(); i++) {
                JSONObject pv = pvs.getJSONObject(i);
                String[] mv = pv.getString("moves").split(" ");
                lines.add(b.san(mv[0]) + " (" + mv[0] + ")  [" + score(pv, b.whiteToMove) + "]  línea: " + b.line(mv, 8));
            }
            source = "Lichess cloud eval, profundidad " + e.optInt("depth") + " (motor local no disponible)";
        } catch (Exception ignored) {}
        if (lines.isEmpty()) {
            try {
                JSONObject s = new JSONObject(get("https://stockfish.online/api/s/v2.php?depth=15&fen=" + URLEncoder.encode(pos, "UTF-8")));
                if (s.optBoolean("success")) {
                    String[] mv = s.optString("continuation").split(" ");
                    String first = b.san(mv[0]);
                    boolean dup = false;
                    for (String l : lines) if (l.startsWith(first + " ")) dup = true;
                    if (!dup) {
                        String sc = s.isNull("mate") ? String.format(Locale.US, "%+.2f", s.optDouble("evaluation"))
                                : "mate en " + s.optInt("mate");
                        lines.add(first + "  [" + sc + "]  línea: " + b.line(mv, 8));
                    }
                    source += (source.isEmpty() ? "" : " + ") + "Stockfish Online (profundidad 15)";
                }
            } catch (Exception ignored) {}
        }
        if (lines.isEmpty() && solution.length > movesPlayed) {
            lines.add(b.san(solution[movesPlayed]) + "  [jugada de la solución oficial]");
            source = "solución oficial del puzzle (motor no disponible)";
        }
        if (lines.isEmpty()) return out + "No se pudo obtener evaluación del motor para " + pos;
        for (int i = 0; i < lines.size(); i++) out.append(i + 1).append(". ").append(lines.get(i)).append('\n');
        if (lines.size() < top) out.append("(Solo hay ").append(lines.size()).append(" líneas disponibles en la evaluación.)\n");
        out.append("Fuente: ").append(source).append(". Evaluación desde el punto de vista de las blancas (+ = ventaja blanca). "
                + "Entre paréntesis, la jugada en notación UCI (casilla origen→destino) por si la abreviatura es ambigua.");
        return out.toString();
    }

    private static String score(JSONObject pv, boolean whiteToMove) {
        if (pv.has("mate")) return "mate en " + pv.optInt("mate");
        return String.format(Locale.US, "%+.2f", pv.optInt("cp") / 100.0);
    }

    private ChessTools() {}
}
