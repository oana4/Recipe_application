package com.semanticweb.hw1.scraper;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import java.io.File;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Random;
import java.util.Set;

public final class ScrapeRecipesToXml {
    private static final String DEFAULT_COLLECTION_URL =
            "https://www.bbcgoodfood.com/recipes/collection/budget-autumn";

    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/123.0.0.0 Safari/537.36";

    private static final int TIMEOUT_SECONDS = 20;
    private static final int MAX_FETCH_RETRIES = 4;
    private static final int POLITENESS_DELAY_MS = 600;

    private static final String[] CUISINES = new String[]{
            "Italian", "Asian", "Mexican", "French", "Mediterranean", "Indian",
            "American", "Middle Eastern", "British", "Spanish", "Greek", "Thai"
    };

    private static final String[] DIFFICULTIES = new String[]{
            "Beginner", "Intermediate", "Advanced"
    };

    private static final String[] USER_SKILL_LEVELS = DIFFICULTIES;

    private ScrapeRecipesToXml() {}

    public static void main(String[] args) throws Exception {
        String outPath = args.length >= 1 ? args[0] : "output/recipes.xml";
        int recipeCount = args.length >= 2 ? Integer.parseInt(args[1]) : 20;
        long seed = args.length >= 3 ? Long.parseLong(args[2]) : System.currentTimeMillis();
        String collectionUrl = args.length >= 4 ? args[3] : DEFAULT_COLLECTION_URL;

        if (recipeCount < 20) {
            throw new IllegalArgumentException("Recipe count must be at least 20.");
        }

        Random rnd = new Random(seed);

        List<ScrapedRecipe> titles = scrapeRecipeTitles(collectionUrl, recipeCount);
        List<Recipe> recipes = assignRandomMetadata(titles, rnd);
        User user = randomUser(rnd);

        writeXml(outPath, recipes, user, collectionUrl, seed);

        System.out.println("Wrote " + recipes.size() + " recipes to " + outPath);
    }

    private static List<ScrapedRecipe> scrapeRecipeTitles(String collectionUrl, int needed) throws Exception {
        URI base = URI.create(collectionUrl);

        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(collectionUrl);

        Set<String> visited = new LinkedHashSet<>();
        Set<ScrapedRecipe> scraped = new LinkedHashSet<>();

        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .build();

        while (!queue.isEmpty() && scraped.size() < needed) {
            String url = queue.removeFirst();
            if (!visited.add(url)) continue;

            String html = fetchHtml(client, url);

            List<ScrapedRecipe> fromJsonLd = extractFromJsonLd(html);
            for (ScrapedRecipe r : fromJsonLd) {
                if (scraped.size() >= needed) break;
                if (!isValidRecipeUrl(r.sourceUrl())) continue;
                String normalized = normalizeTitle(r.title());
                if (normalized.isBlank() || normalized.length() < 4) continue;
                scraped.add(new ScrapedRecipe(normalized, absolutize(base, r.sourceUrl())));
            }

            if (scraped.size() < needed) {
                List<ScrapedRecipe> fromAnchors = extractFromAnchors(html);
                for (ScrapedRecipe r : fromAnchors) {
                    if (scraped.size() >= needed) break;
                    String absoluteUrl = absolutize(base, r.sourceUrl());
                    if (!isValidRecipeUrl(absoluteUrl)) continue;
                    String normalized = normalizeTitle(r.title());
                    if (normalized.isBlank() || normalized.length() < 4) continue;
                    scraped.add(new ScrapedRecipe(normalized, absoluteUrl));
                }
            }

            if (url.equals(collectionUrl)) {
                queue.addLast(collectionUrl + "?page=1");
                queue.addLast(collectionUrl + "?page=2");
                queue.addLast(collectionUrl + "?page=3");
            }
        }

        if (scraped.size() < needed) {
            throw new IllegalStateException(
                    "Only found " + scraped.size() + " unique recipes; needed " + needed + ". " +
                            "Try again later or increase pagination candidates."
            );
        }

        return new ArrayList<>(scraped).subList(0, needed);
    }

    private static String fetchHtml(HttpClient client, String url) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= MAX_FETCH_RETRIES; attempt++) {
            try {
                HttpRequest req = HttpRequest.newBuilder()
                        .uri(URI.create(url))
                        .timeout(java.time.Duration.ofSeconds(TIMEOUT_SECONDS))
                        .header("User-Agent", USER_AGENT)
                        .header("Accept-Language", "en-GB,en;q=0.9")
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .GET()
                        .build();

                HttpResponse<String> resp = client.send(req, HttpResponse.BodyHandlers.ofString());
                int status = resp.statusCode();
                if (status < 200 || status >= 300) {
                    throw new IllegalStateException("HTTP " + status + " for " + url);
                }

                Thread.sleep(POLITENESS_DELAY_MS);
                return resp.body();
            } catch (Exception e) {
                last = e;
                Thread.sleep(300L * attempt);
            }
        }
        throw Objects.requireNonNull(last);
    }

    private static String normalizeTitle(String s) {
        if (s == null) return "";
        String cleaned = s
                .replace('\u00A0', ' ')
                .replace("&amp;", "&")
                .replaceAll("\\s+", " ")
                .trim();

        cleaned = cleaned.replaceFirst("(?i)^recipe:\\s*", "");
        cleaned = cleaned.replaceFirst("(?i)\\s*-\\s*bbc\\s+good\\s+food\\s*$", "");
        return cleaned.trim();
    }

    private static boolean isValidRecipeUrl(String url) {
        if (url == null) return false;
        String u = url.toLowerCase(Locale.ROOT);
        if (!u.contains("/recipes/")) return false;
        if (u.contains("/recipes/collection/")) return false;
        if (u.contains("/recipes/category/")) return false;
        if (u.contains("/recipes/search")) return false;
        return true;
    }

    private static String absolutize(URI base, String maybeRelative) {
        if (maybeRelative == null) return "";
        String s = maybeRelative.trim();
        if (s.isBlank()) return "";
        if (s.startsWith("http://") || s.startsWith("https://")) return s;
        if (s.startsWith("//")) return base.getScheme() + ":" + s;
        if (s.startsWith("/")) return base.getScheme() + "://" + base.getHost() + s;
        return base.resolve(s).toString();
    }

    private static List<ScrapedRecipe> extractFromJsonLd(String html) {
        List<String> blocks = extractScriptBlocks(html, "application/ld+json");
        List<ScrapedRecipe> out = new ArrayList<>();

        for (String json : blocks) {
            String lower = json.toLowerCase(Locale.ROOT);
            if (!lower.contains("itemlist") && !lower.contains("itemlistelement")) continue;
            if (!lower.contains("/recipes/")) continue;

            int idx = 0;
            while (idx < json.length()) {
                int urlKey = indexOfJsonKey(json, "url", idx);
                if (urlKey < 0) break;
                String url = readJsonStringValue(json, urlKey);
                idx = urlKey + 5;
                if (url == null || url.isBlank() || !url.toLowerCase(Locale.ROOT).contains("/recipes/")) continue;

                int backStart = Math.max(0, urlKey - 600);
                int nameKey = lastIndexOfJsonKey(json, "name", backStart, urlKey);
                String name = nameKey >= 0 ? readJsonStringValue(json, nameKey) : "";
                if (name == null || name.isBlank()) name = "";

                out.add(new ScrapedRecipe(name, url));
            }
        }

        List<ScrapedRecipe> normalized = new ArrayList<>(out.size());
        for (ScrapedRecipe r : out) {
            String title = r.title();
            if (title == null || title.isBlank()) {
                title = titleFromUrl(r.sourceUrl());
            }
            normalized.add(new ScrapedRecipe(title, r.sourceUrl()));
        }
        return normalized;
    }

    private static String titleFromUrl(String url) {
        if (url == null) return "";
        String u = url;
        int q = u.indexOf('?');
        if (q >= 0) u = u.substring(0, q);
        if (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        int lastSlash = u.lastIndexOf('/');
        if (lastSlash < 0 || lastSlash == u.length() - 1) return "";
        String slug = u.substring(lastSlash + 1);
        slug = slug.replace('-', ' ').replace('_', ' ').trim();
        if (slug.isBlank()) return "";
        String[] parts = slug.split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (p.isBlank()) continue;
            if (!sb.isEmpty()) sb.append(' ');
            sb.append(Character.toUpperCase(p.charAt(0)));
            if (p.length() > 1) sb.append(p.substring(1));
        }
        return sb.toString();
    }

    private static List<ScrapedRecipe> extractFromAnchors(String html) {
        List<ScrapedRecipe> out = new ArrayList<>();
        if (html == null || html.isBlank()) return out;

        String lower = html.toLowerCase(Locale.ROOT);
        int idx = 0;
        while (idx < lower.length()) {
            int aStart = lower.indexOf("<a", idx);
            if (aStart < 0) break;
            int tagEnd = lower.indexOf(">", aStart);
            if (tagEnd < 0) break;

            String aTag = html.substring(aStart, tagEnd + 1);
            String href = extractHtmlAttr(aTag, "href");
            if (href != null && href.toLowerCase(Locale.ROOT).contains("/recipes/")) {
                int aClose = lower.indexOf("</a>", tagEnd);
                if (aClose > 0) {
                    String inner = html.substring(tagEnd + 1, aClose);
                    String title = stripHtml(inner);
                    title = normalizeTitle(title);
                    if (!title.isBlank()) {
                        out.add(new ScrapedRecipe(title, href));
                    }
                    idx = aClose + 4;
                    continue;
                }
            }
            idx = tagEnd + 1;
        }
        return out;
    }

    private static String extractHtmlAttr(String tag, String attr) {
        if (tag == null) return null;
        String lower = tag.toLowerCase(Locale.ROOT);
        String needle = attr.toLowerCase(Locale.ROOT) + "=";
        int i = lower.indexOf(needle);
        if (i < 0) return null;
        int start = i + needle.length();
        if (start >= tag.length()) return null;
        char q = tag.charAt(start);
        if (q != '"' && q != '\'') return null;
        int end = tag.indexOf(q, start + 1);
        if (end < 0) return null;
        return tag.substring(start + 1, end);
    }

    private static String stripHtml(String s) {
        if (s == null) return "";
        String noTags = s.replaceAll("(?s)<[^>]*>", " ");
        return noTags.replaceAll("\\s+", " ").trim();
    }

    private static List<String> extractScriptBlocks(String html, String typeAttrValue) {
        List<String> blocks = new ArrayList<>();
        if (html == null || html.isBlank()) return blocks;
        String lower = html.toLowerCase(Locale.ROOT);
        String typeNeedle = "type=\"" + typeAttrValue.toLowerCase(Locale.ROOT) + "\"";
        int idx = 0;
        while (idx < lower.length()) {
            int scriptOpen = lower.indexOf("<script", idx);
            if (scriptOpen < 0) break;
            int openEnd = lower.indexOf(">", scriptOpen);
            if (openEnd < 0) break;
            String openTag = lower.substring(scriptOpen, Math.min(openEnd + 1, lower.length()));
            if (openTag.contains(typeNeedle)) {
                int scriptClose = lower.indexOf("</script>", openEnd);
                if (scriptClose > 0) {
                    String content = html.substring(openEnd + 1, scriptClose).trim();
                    if (!content.isBlank()) blocks.add(content);
                    idx = scriptClose + 9;
                    continue;
                }
            }
            idx = openEnd + 1;
        }
        return blocks;
    }

    private static int indexOfJsonKey(String json, String key, int fromIndex) {
        String needle = "\"" + key + "\"";
        return json.indexOf(needle, fromIndex);
    }

    private static int lastIndexOfJsonKey(String json, String key, int fromInclusive, int toExclusive) {
        String needle = "\"" + key + "\"";
        int idx = json.lastIndexOf(needle, toExclusive);
        return idx >= fromInclusive ? idx : -1;
    }

    private static String readJsonStringValue(String json, int keyIndex) {
        int colon = json.indexOf(':', keyIndex);
        if (colon < 0) return null;
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != '"') return null;
        i++;

        StringBuilder sb = new StringBuilder();
        boolean escape = false;
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (escape) {
                switch (c) {
                    case '"', '\\', '/' -> sb.append(c);
                    case 'b' -> sb.append('\b');
                    case 'f' -> sb.append('\f');
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case 'u' -> {
                        if (i + 3 < json.length()) {
                            String hex = json.substring(i, i + 4);
                            try {
                                sb.append((char) Integer.parseInt(hex, 16));
                                i += 4;
                            } catch (NumberFormatException ex) {
                            }
                        }
                    }
                    default -> sb.append(c);
                }
                escape = false;
                continue;
            }
            if (c == '\\') {
                escape = true;
                continue;
            }
            if (c == '"') {
                break;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static List<Recipe> assignRandomMetadata(List<ScrapedRecipe> scraped, Random rnd) {
        List<Recipe> recipes = new ArrayList<>(scraped.size());
        for (int i = 0; i < scraped.size(); i++) {
            ScrapedRecipe sr = scraped.get(i);
            String cuisine1 = CUISINES[rnd.nextInt(CUISINES.length)];
            String cuisine2 = CUISINES[rnd.nextInt(CUISINES.length)];
            while (cuisine2.equals(cuisine1)) {
                cuisine2 = CUISINES[rnd.nextInt(CUISINES.length)];
            }

            String difficulty = DIFFICULTIES[rnd.nextInt(DIFFICULTIES.length)];

            recipes.add(new Recipe(
                    i + 1,
                    sr.title(),
                    cuisine1,
                    cuisine2,
                    difficulty,
                    sr.sourceUrl()
            ));
        }
        return recipes;
    }

    private static User randomUser(Random rnd) {
        String[] names = {"Oana", "Andrei", "Maria", "Ioana", "Alex", "Elena"};
        String[] surnames = {"Lascu", "Popescu", "Ionescu", "Dumitru", "Stan", "Marin"};

        String name = names[rnd.nextInt(names.length)];
        String surname = surnames[rnd.nextInt(surnames.length)];
        String skill = USER_SKILL_LEVELS[rnd.nextInt(USER_SKILL_LEVELS.length)];
        String preferredCuisine = CUISINES[rnd.nextInt(CUISINES.length)];
        return new User(name, surname, skill, preferredCuisine);
    }

    private static void writeXml(
            String outPath,
            List<Recipe> recipes,
            User user,
            String collectionUrl,
            long seed
    ) throws Exception {
        File outFile = new File(outPath);
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IllegalStateException("Could not create output directory: " + parent);
        }

        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        DocumentBuilder db = dbf.newDocumentBuilder();
        org.w3c.dom.Document xml = db.newDocument();

        org.w3c.dom.Element root = xml.createElement("recipeRecommendationInput");
        root.setAttribute("generatedAt", Instant.now().toString());
        root.setAttribute("sourceCollection", collectionUrl);
        root.setAttribute("seed", Long.toString(seed));
        xml.appendChild(root);

        org.w3c.dom.Element userEl = xml.createElement("user");
        appendText(xml, userEl, "name", user.name());
        appendText(xml, userEl, "surname", user.surname());
        appendText(xml, userEl, "cookingSkillLevel", user.cookingSkillLevel());
        appendText(xml, userEl, "preferredCuisineType", user.preferredCuisineType());
        root.appendChild(userEl);

        org.w3c.dom.Element recipesEl = xml.createElement("recipes");
        for (Recipe r : recipes) {
            org.w3c.dom.Element recEl = xml.createElement("recipe");
            recEl.setAttribute("id", Integer.toString(r.id()));

            appendText(xml, recEl, "title", r.title());

            org.w3c.dom.Element cuisinesEl = xml.createElement("cuisineTypes");
            appendText(xml, cuisinesEl, "cuisineType", r.cuisineType1());
            appendText(xml, cuisinesEl, "cuisineType", r.cuisineType2());
            recEl.appendChild(cuisinesEl);

            appendText(xml, recEl, "difficultyLevel", r.difficultyLevel());

            if (r.sourceUrl() != null && !r.sourceUrl().isBlank()) {
                appendText(xml, recEl, "sourceUrl", r.sourceUrl());
            }

            recipesEl.appendChild(recEl);
        }
        root.appendChild(recipesEl);

        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer t = tf.newTransformer();
        t.setOutputProperty(OutputKeys.INDENT, "yes");
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");

        t.transform(new DOMSource(xml), new StreamResult(outFile));
    }

    private static void appendText(org.w3c.dom.Document xml, org.w3c.dom.Element parent, String name, String value) {
        org.w3c.dom.Element el = xml.createElement(name);
        el.appendChild(xml.createTextNode(value));
        parent.appendChild(el);
    }

    private record ScrapedRecipe(String title, String sourceUrl) {}

    private record Recipe(
            int id,
            String title,
            String cuisineType1,
            String cuisineType2,
            String difficultyLevel,
            String sourceUrl
    ) {}

    private record User(
            String name,
            String surname,
            String cookingSkillLevel,
            String preferredCuisineType
    ) {}
}

