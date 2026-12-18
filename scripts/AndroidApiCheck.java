/*
 * Copyright 2026 Kamil Krzywański
 */
// SPDX-License-Identifier: Apache-2.0

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Lists every class, method and field of java.* and javax.* that the dex code of the library uses and
 * that Android's api-versions.xml dates after the minimum API level, with the method that uses it.
 * scripts/android-api-check.sh runs it on what D8 makes of the jar, so what D8 rewrites for older
 * devices (backported methods, records, lambdas, string concatenation) is not reported. See
 * docs/ANDROID.md.
 *
 * <p>Arguments: {@code <api-versions.xml> <dexdump -d output> <min api> <package to check>
 * [--skip <package>]... [--allow-missing <package>]... [--desugared <file>]}, packages as dex
 * descriptors such as {@code Lio/github/kamilkrzywanski/barleader/}. {@code --desugared} names
 * the list of what core library desugaring provides at that level ({@code desugared_apis_*.txt} of
 * desugar_jdk_libs_configuration: a class per line, or a class, {@code #} and a member), which
 * counts as present. Exits 1 when it lists anything.
 */
public final class AndroidApiCheck {
    private record Api(int since, Map<String, Integer> members, List<String> supers) {}

    private static final Pattern MEMBER = Pattern.compile(
            "L((?:java|javax)/[\\w/$]+);\\.([\\w<>$]+):(\\([^)]*\\)[\\w/\\[;$]+|[\\w/\\[;$]+)");
    private static final Pattern TYPE = Pattern.compile("\\bL((?:java|javax)/[\\w/$]+);");
    private static final int ABSENT = Integer.MAX_VALUE;

    public static void main(String[] args) throws Exception {
        Map<String, Api> api = load(Path.of(args[0]));
        int min = Integer.parseInt(args[2]);
        String check = args[3];
        List<String> skip = new ArrayList<>();
        List<String> allowMissing = new ArrayList<>();
        Set<String> desugared = new HashSet<>();
        for (int i = 4; i + 1 < args.length; i += 2) {
            switch (args[i]) {
                case "--skip" -> skip.add(args[i + 1]);
                case "--allow-missing" -> allowMissing.add(args[i + 1]);
                case "--desugared" -> desugared.addAll(Files.readAllLines(Path.of(args[i + 1])));
                default -> throw new IllegalArgumentException(args[i]);
            }
        }
        TreeMap<String, TreeSet<String>> found = new TreeMap<>();
        String owner = "";
        String method = "";
        try (BufferedReader in = Files.newBufferedReader(Path.of(args[1]), StandardCharsets.ISO_8859_1)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("  Class descriptor  : '")) {
                    owner = line.substring(23, line.length() - 1);
                    continue;
                }
                if (line.startsWith("      name          : '")) {
                    method = line.substring(23, line.length() - 1);
                    continue;
                }
                if (!line.contains("|") || !owner.startsWith(check) || skip.stream().anyMatch(owner::startsWith)) {
                    continue;
                }
                String where = owner.substring(1, owner.length() - 1).replace('/', '.') + "." + method;
                Matcher m = MEMBER.matcher(line);
                while (m.find()) {
                    String type = m.group(1);
                    String member = m.group(3).startsWith("(") ? m.group(2) + m.group(3) : m.group(2);
                    if (!api.containsKey(type) || desugared(api, desugared, type, member, new HashSet<>())) {
                        continue;                       // a class Android lacks is reported below
                    }
                    Integer since = memberSince(api, type, member, new HashSet<>());
                    if (since == null && (type.equals("java/lang/StringBuilder") || type.equals("java/lang/StringBuffer"))) {
                        since = 1;                      // inherited from AbstractStringBuilder, which the file leaves out
                    }
                    int level = since == null ? ABSENT : since;
                    if (level > min) {
                        found.computeIfAbsent(label(level) + " " + type.replace('/', '.') + "." + member, k -> new TreeSet<>()).add(where);
                    }
                }
                m = TYPE.matcher(line);
                while (m.find()) {
                    String type = m.group(1);
                    Api a = api.get(type);
                    if (a == null && allowMissing.stream().anyMatch(type::startsWith)
                            || desugared.stream().anyMatch(d -> d.equals(type) || d.startsWith(type + "#"))) {
                        continue;
                    }
                    int level = a == null ? ABSENT : a.since;
                    if (level > min) {
                        found.computeIfAbsent(label(level) + " class " + type.replace('/', '.'), k -> new TreeSet<>()).add(where);
                    }
                }
            }
        }
        found.forEach((what, sites) -> {
            System.out.println(what);
            sites.forEach(site -> System.out.println("    " + site));
        });
        if (!found.isEmpty()) {
            System.out.println("Android API " + min + " lacks the above; see docs/ANDROID.md");
            System.exit(1);
        }
        System.out.println("Nothing the library uses is missing from Android API " + min + ".");
    }

    /** Whether desugaring provides the member, declared on the type or on one of its supertypes. */
    private static boolean desugared(Map<String, Api> api, Set<String> desugared, String type, String member, Set<String> seen) {
        if (desugared.isEmpty() || !seen.add(type)) {
            return false;
        }
        if (desugared.contains(type) || desugared.contains(type + "#" + member)) {
            return true;
        }
        Api a = api.get(type);
        return a != null && a.supers.stream().anyMatch(parent -> desugared(api, desugared, parent, member, seen));
    }

    private static String label(int level) {
        return level == ABSENT ? "not on Android:" : "API " + level + ":";
    }

    private static Integer memberSince(Map<String, Api> api, String type, String member, Set<String> seen) {
        Api a = api.get(type);
        if (a == null || !seen.add(type)) {
            return null;
        }
        Integer since = a.members.get(member);
        if (since != null) {
            return since;
        }
        Integer best = null;
        for (String parent : a.supers) {
            Integer s = memberSince(api, parent, member, seen);
            if (s != null && (best == null || s < best)) {
                best = s;
            }
        }
        return best;
    }

    /** The API level of a {@code since}: "24", or from Android 16 on "36.1", "37.0", whose minor version does not matter here. */
    private static int level(String since) {
        int dot = since.indexOf('.');
        return Integer.parseInt(dot < 0 ? since : since.substring(0, dot));
    }

    private static Map<String, Api> load(Path xml) throws Exception {
        NodeList classes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.toFile())
                .getDocumentElement().getElementsByTagName("class");
        Map<String, Api> out = new HashMap<>();
        for (int i = 0; i < classes.getLength(); i++) {
            Element c = (Element) classes.item(i);
            int since = c.hasAttribute("since") ? level(c.getAttribute("since")) : 1;
            Map<String, Integer> members = new HashMap<>();
            List<String> supers = new ArrayList<>();
            for (Node n = c.getFirstChild(); n != null; n = n.getNextSibling()) {
                if (n instanceof Element e) {
                    switch (e.getTagName()) {
                        case "method", "field" -> members.put(e.getAttribute("name"),
                                e.hasAttribute("since") ? level(e.getAttribute("since")) : since);
                        case "extends", "implements" -> supers.add(e.getAttribute("name"));
                        default -> { }
                    }
                }
            }
            out.put(c.getAttribute("name"), new Api(since, members, supers));
        }
        return out;
    }
}
