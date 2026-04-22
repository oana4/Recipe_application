package com.semanticweb.hw1.web;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.XMLConstants;
import javax.xml.namespace.NamespaceContext;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

public final class RecipeWebServer {
    private static final int DEFAULT_PORT = 8080;
    private static final String DEFAULT_XML_PATH = "output/recipes.xml";
    private static final String DEFAULT_XSD_PATH = "schema/recipes.xsd";
    private static final String DEFAULT_XSL_PATH = "xsl/recipes.xsl";

    private static final List<String> CUISINES = List.of(
            "Italian", "Asian", "Mexican", "French", "Mediterranean", "Indian",
            "American", "Middle Eastern", "British", "Spanish", "Greek", "Thai"
    );
    private static final List<String> DIFFICULTIES = List.of("Beginner", "Intermediate", "Advanced");

    private static volatile AppState state;

    private RecipeWebServer() {}

    public static void main(String[] args) throws Exception {
        int port = args.length >= 1 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
        String xmlPath = args.length >= 2 ? args[1] : DEFAULT_XML_PATH;
        String xsdPath = args.length >= 3 ? args[2] : DEFAULT_XSD_PATH;
        String xslPath = args.length >= 4 ? args[3] : DEFAULT_XSL_PATH;

        state = loadState(xmlPath, xsdPath);

        HttpServer server = HttpServer.create(new InetSocketAddress(port), 0);
        server.createContext("/", new IndexHandler());
        server.createContext("/recipe", new RecipeDetailsHandler());
        server.createContext("/add-recipe", new AddRecipeHandler(xmlPath, xsdPath));
        server.createContext("/add-user", new AddUserHandler(xmlPath, xsdPath));
        server.createContext("/recommend/skill", new RecommendSkillHandler());
        server.createContext("/recommend/skill-cuisine", new RecommendSkillCuisineHandler());
        server.createContext("/recipes-xsl", new RecipesXslHandler(xmlPath, xsdPath, xslPath));
        server.createContext("/reload", new ReloadHandler(xmlPath, xsdPath));
        server.createContext("/assets/styles.css", new CssHandler());
        server.setExecutor(null);
        server.start();

        System.out.println("Recipe web server running at http://localhost:" + port);
        System.out.println("XML: " + new File(xmlPath).getAbsolutePath());
        System.out.println("XSD: " + new File(xsdPath).getAbsolutePath());
        System.out.println("XSL: " + new File(xslPath).getAbsolutePath());
    }

    private static AppState loadState(String xmlPath, String xsdPath) throws Exception {
        File xmlFile = new File(xmlPath);
        if (!xmlFile.exists()) {
            throw new IllegalStateException("XML not found at: " + xmlFile.getAbsolutePath());
        }
        File xsdFile = new File(xsdPath);
        if (!xsdFile.exists()) {
            throw new IllegalStateException("XSD not found at: " + xsdFile.getAbsolutePath());
        }

        org.w3c.dom.Document doc = parseXml(xmlFile);
        validateXml(doc, xsdFile);

        User user = readSingleUser(doc);
        List<Recipe> recipes = readAllRecipes(doc);

        String generatedAt = Optional.ofNullable(doc.getDocumentElement().getAttribute("generatedAt"))
                .filter(s -> !s.isBlank())
                .orElse("unknown");
        String seed = Optional.ofNullable(doc.getDocumentElement().getAttribute("seed"))
                .filter(s -> !s.isBlank())
                .orElse("unknown");
        String sourceCollection = Optional.ofNullable(doc.getDocumentElement().getAttribute("sourceCollection"))
                .filter(s -> !s.isBlank())
                .orElse("");

        return new AppState(doc, xmlFile.getAbsolutePath(), xsdFile.getAbsolutePath(), user, recipes, generatedAt, seed, sourceCollection, Instant.now());
    }

    private static org.w3c.dom.Document parseXml(File xmlFile) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        DocumentBuilder db = dbf.newDocumentBuilder();
        return db.parse(xmlFile);
    }

    private static void validateXml(org.w3c.dom.Document doc, File xsdFile) throws Exception {
        SchemaFactory sf = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        sf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        Schema schema = sf.newSchema(xsdFile);
        Validator validator = schema.newValidator();
        validator.validate(new DOMSource(doc));
    }

    private static void saveXml(org.w3c.dom.Document doc, File outFile) throws Exception {
        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer t = tf.newTransformer();
        t.setOutputProperty(OutputKeys.INDENT, "yes");
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        t.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
        t.transform(new DOMSource(doc), new StreamResult(outFile));
    }

    private static void validateAndSave(org.w3c.dom.Document doc, String xmlPath, String xsdPath) throws Exception {
        validateXml(doc, new File(xsdPath));
        saveXml(doc, new File(xmlPath));
        state = loadState(xmlPath, xsdPath);
    }

    private static User readSingleUser(org.w3c.dom.Document doc) throws Exception {
        XPath xp = newXPath();
        Node user = (Node) xp.evaluate("/recipeRecommendationInput/user", doc, XPathConstants.NODE);
        if (user == null) throw new IllegalStateException("Missing /recipeRecommendationInput/user");

        String name = text(xp, "name", user);
        String surname = text(xp, "surname", user);
        String skill = text(xp, "cookingSkillLevel", user);
        String preferredCuisine = text(xp, "preferredCuisineType", user);
        return new User(name, surname, skill, preferredCuisine);
    }

    private static List<Recipe> readAllRecipes(org.w3c.dom.Document doc) throws Exception {
        XPath xp = newXPath();
        NodeList nodes = (NodeList) xp.evaluate("/recipeRecommendationInput/recipes/recipe", doc, XPathConstants.NODESET);
        List<Recipe> out = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            Element el = (Element) nodes.item(i);
            out.add(recipeFromElement(xp, el));
        }
        return out;
    }

    private static Recipe recipeFromElement(XPath xp, Element el) throws Exception {
        int id = Integer.parseInt(el.getAttribute("id"));
        String title = text(xp, "title", el);
        NodeList cuisines = (NodeList) xp.evaluate("cuisineTypes/cuisineType", el, XPathConstants.NODESET);
        if (cuisines.getLength() != 2) {
            throw new IllegalStateException("Recipe id=" + id + " must have exactly 2 cuisineType elements.");
        }
        String c1 = cuisines.item(0).getTextContent().trim();
        String c2 = cuisines.item(1).getTextContent().trim();
        String difficulty = text(xp, "difficultyLevel", el);
        String sourceUrl = Optional.ofNullable((String) xp.evaluate("sourceUrl", el, XPathConstants.STRING))
                .map(String::trim)
                .filter(s -> !s.isBlank())
                .orElse("");
        return new Recipe(id, title, c1, c2, difficulty, sourceUrl);
    }

    private static String text(XPath xp, String child, Node parent) throws Exception {
        String v = (String) xp.evaluate(child, parent, XPathConstants.STRING);
        return v == null ? "" : v.trim();
    }

    private static String xpathLiteral(String s) {
        return "'" + s.replace("'", "") + "'";
    }

    private static XPath newXPath() {
        XPath xp = XPathFactory.newInstance().newXPath();
        xp.setNamespaceContext(new NamespaceContext() {
            @Override public String getNamespaceURI(String prefix) { return XMLConstants.NULL_NS_URI; }
            @Override public String getPrefix(String namespaceURI) { return null; }
            @Override public java.util.Iterator<String> getPrefixes(String namespaceURI) { return Collections.emptyIterator(); }
        });
        return xp;
    }

    private static final class IndexHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }
                Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());

                String cuisine = normalizeEnum(q.getOrDefault("cuisine", ""), CUISINES);
                String difficulty = normalizeEnum(q.getOrDefault("difficulty", ""), DIFFICULTIES);
                String search = Optional.ofNullable(q.get("search")).orElse("").trim();
                if (search.length() > 80) search = search.substring(0, 80);

                AppState s = state;
                FilterResult result = filterUsingXPath(s.xmlDoc(), cuisine, difficulty, search);

                String html = renderIndex(s, cuisine, difficulty, search, result);
                sendHtml(ex, 200, html);
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class RecipeDetailsHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }
                Map<String, String> q = parseQuery(ex.getRequestURI().getRawQuery());
                String idRaw = Optional.ofNullable(q.get("id")).orElse("").trim();
                int id = Integer.parseInt(idRaw);

                AppState s = state;
                XPath xp = newXPath();
                Node node = (Node) xp.evaluate("/recipeRecommendationInput/recipes/recipe[@id=" + id + "]", s.xmlDoc(), XPathConstants.NODE);
                if (node == null) {
                    sendHtml(ex, 404, renderSimplePage("Recipe not found", "<p class=\"small\">No recipe with id " + escape(idRaw) + ".</p>"));
                    return;
                }
                Recipe r = recipeFromElement(xp, (Element) node);
                sendHtml(ex, 200, renderRecipeDetails(s, r));
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class AddRecipeHandler implements HttpHandler {
        private final String xmlPath;
        private final String xsdPath;

        private AddRecipeHandler(String xmlPath, String xsdPath) {
            this.xmlPath = xmlPath;
            this.xsdPath = xsdPath;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if ("GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendHtml(ex, 200, renderAddRecipeForm(state, Collections.emptyList(), new HashMap<>()));
                    return;
                }
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }

                Map<String, String> form = readForm(ex);
                Map<String, String> values = new HashMap<>(form);
                List<String> errors = validateRecipeForm(form);
                if (!errors.isEmpty()) {
                    sendHtml(ex, 400, renderAddRecipeForm(state, errors, values));
                    return;
                }

                org.w3c.dom.Document doc = state.xmlDoc();
                XPath xp = newXPath();
                Node recipesNode = (Node) xp.evaluate("/recipeRecommendationInput/recipes", doc, XPathConstants.NODE);
                if (recipesNode == null) throw new IllegalStateException("Missing /recipeRecommendationInput/recipes");

                int nextId = nextRecipeId(doc);

                Element rec = doc.createElement("recipe");
                rec.setAttribute("id", Integer.toString(nextId));
                appendText(doc, rec, "title", form.get("title").trim());

                Element cuisinesEl = doc.createElement("cuisineTypes");
                appendText(doc, cuisinesEl, "cuisineType", normalizeEnum(form.get("cuisine1"), CUISINES));
                appendText(doc, cuisinesEl, "cuisineType", normalizeEnum(form.get("cuisine2"), CUISINES));
                rec.appendChild(cuisinesEl);

                appendText(doc, rec, "difficultyLevel", normalizeEnum(form.get("difficulty"), DIFFICULTIES));

                String sourceUrl = Optional.ofNullable(form.get("sourceUrl")).orElse("").trim();
                if (!sourceUrl.isBlank()) {
                    appendText(doc, rec, "sourceUrl", sourceUrl);
                }

                recipesNode.appendChild(rec);
                validateAndSave(doc, xmlPath, xsdPath);
                redirect(ex, "/recipe?id=" + nextId);
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class AddUserHandler implements HttpHandler {
        private final String xmlPath;
        private final String xsdPath;

        private AddUserHandler(String xmlPath, String xsdPath) {
            this.xmlPath = xmlPath;
            this.xsdPath = xsdPath;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if ("GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendHtml(ex, 200, renderUserForm(state, Collections.emptyList(), userToMap(state.user())));
                    return;
                }
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }

                Map<String, String> form = readForm(ex);
                Map<String, String> values = new HashMap<>(form);
                List<String> errors = validateUserForm(form);
                if (!errors.isEmpty()) {
                    sendHtml(ex, 400, renderUserForm(state, errors, values));
                    return;
                }

                org.w3c.dom.Document doc = state.xmlDoc();
                XPath xp = newXPath();
                Node userNode = (Node) xp.evaluate("/recipeRecommendationInput/user", doc, XPathConstants.NODE);
                if (userNode == null) throw new IllegalStateException("Missing /recipeRecommendationInput/user");

                while (userNode.hasChildNodes()) {
                    userNode.removeChild(userNode.getFirstChild());
                }
                appendText(doc, (Element) userNode, "name", form.get("name").trim());
                appendText(doc, (Element) userNode, "surname", form.get("surname").trim());
                appendText(doc, (Element) userNode, "cookingSkillLevel", normalizeEnum(form.get("cookingSkillLevel"), DIFFICULTIES));
                appendText(doc, (Element) userNode, "preferredCuisineType", normalizeEnum(form.get("preferredCuisineType"), CUISINES));

                validateAndSave(doc, xmlPath, xsdPath);
                redirect(ex, "/");
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class RecommendSkillHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }
                AppState s = state;
                FilterResult fr = recommendBySkill(s.xmlDoc(), s.user().cookingSkillLevel());
                sendHtml(ex, 200, renderRecommendations(s, "Recommendations by skill level", fr));
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class RecommendSkillCuisineHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }
                AppState s = state;
                FilterResult fr = recommendBySkillAndCuisine(s.xmlDoc(), s.user().cookingSkillLevel(), s.user().preferredCuisineType());
                sendHtml(ex, 200, renderRecommendations(s, "Recommendations by skill + preferred cuisine", fr));
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class RecipesXslHandler implements HttpHandler {
        private final String xmlPath;
        private final String xsdPath;
        private final String xslPath;

        private RecipesXslHandler(String xmlPath, String xsdPath, String xslPath) {
            this.xmlPath = xmlPath;
            this.xsdPath = xsdPath;
            this.xslPath = xslPath;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }

                AppState s = loadState(xmlPath, xsdPath);
                String html = transformWithXsl(s.xmlDoc(), new File(xslPath), Map.of("userSkill", s.user().cookingSkillLevel()));
                sendHtml(ex, 200, html);
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class ReloadHandler implements HttpHandler {
        private final String xmlPath;
        private final String xsdPath;

        private ReloadHandler(String xmlPath, String xsdPath) {
            this.xmlPath = xmlPath;
            this.xsdPath = xsdPath;
        }

        @Override
        public void handle(HttpExchange ex) throws IOException {
            try {
                if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
                    sendText(ex, 405, "Method Not Allowed");
                    return;
                }
                state = loadState(xmlPath, xsdPath);
                redirect(ex, "/");
            } catch (Exception e) {
                try {
                    sendHtml(ex, 500, renderError(e));
                } catch (Exception ignored) {}
            }
        }
    }

    private static final class CssHandler implements HttpHandler {
        @Override
        public void handle(HttpExchange ex) throws IOException {
            if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
                sendText(ex, 405, "Method Not Allowed");
                return;
            }
            Headers h = ex.getResponseHeaders();
            h.set("Content-Type", "text/css; charset=utf-8");
            byte[] b = AUTUMN_CSS.getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream os = ex.getResponseBody()) {
                os.write(b);
            }
        }
    }

    private static FilterResult filterUsingXPath(org.w3c.dom.Document doc, String cuisine, String difficulty, String search) throws Exception {
        XPath xp = newXPath();

        StringBuilder predicate = new StringBuilder();
        List<String> parts = new ArrayList<>();

        if (!cuisine.isBlank()) {
            parts.add("cuisineTypes/cuisineType=" + xpathLiteral(cuisine));
        }
        if (!difficulty.isBlank()) {
            parts.add("difficultyLevel=" + xpathLiteral(difficulty));
        }
        if (!search.isBlank()) {
            String searchLower = search.toLowerCase(Locale.ROOT).replace("'", "");
            String abcU = "ABCDEFGHIJKLMNOPQRSTUVWXYZ";
            String abcL = "abcdefghijklmnopqrstuvwxyz";
            parts.add("contains(translate(title," + xpathLiteral(abcU) + "," + xpathLiteral(abcL) + ")," + xpathLiteral(searchLower) + ")");
        }

        if (!parts.isEmpty()) {
            predicate.append('[');
            for (int i = 0; i < parts.size(); i++) {
                if (i > 0) predicate.append(" and ");
                predicate.append(parts.get(i));
            }
            predicate.append(']');
        }

        String expr = "/recipeRecommendationInput/recipes/recipe" + predicate;
        NodeList nodes = (NodeList) xp.evaluate(expr, doc, XPathConstants.NODESET);

        List<Recipe> recipes = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            recipes.add(recipeFromElement(xp, (Element) nodes.item(i)));
        }

        return new FilterResult(expr, recipes);
    }

    private static FilterResult recommendBySkill(org.w3c.dom.Document doc, String userSkill) throws Exception {
        String expr;
        String s = normalizeEnum(userSkill, DIFFICULTIES);
        if (s.equals("Beginner")) {
            expr = "/recipeRecommendationInput/recipes/recipe[difficultyLevel='Beginner']";
        } else if (s.equals("Intermediate")) {
            expr = "/recipeRecommendationInput/recipes/recipe[difficultyLevel='Beginner' or difficultyLevel='Intermediate']";
        } else {
            expr = "/recipeRecommendationInput/recipes/recipe";
        }
        return evalRecipesExpr(doc, expr);
    }

    private static FilterResult recommendBySkillAndCuisine(org.w3c.dom.Document doc, String userSkill, String preferredCuisine) throws Exception {
        FilterResult bySkill = recommendBySkill(doc, userSkill);
        String skillExpr;
        String s = normalizeEnum(userSkill, DIFFICULTIES);
        if (s.equals("Beginner")) {
            skillExpr = "(difficultyLevel='Beginner')";
        } else if (s.equals("Intermediate")) {
            skillExpr = "(difficultyLevel='Beginner' or difficultyLevel='Intermediate')";
        } else {
            skillExpr = "true()";
        }
        String c = normalizeEnum(preferredCuisine, CUISINES);
        String cuisineExpr = "cuisineTypes/cuisineType=" + xpathLiteral(c);
        String expr = "/recipeRecommendationInput/recipes/recipe[" + skillExpr + " and " + cuisineExpr + "]";
        return evalRecipesExpr(doc, expr);
    }

    private static FilterResult evalRecipesExpr(org.w3c.dom.Document doc, String expr) throws Exception {
        XPath xp = newXPath();
        NodeList nodes = (NodeList) xp.evaluate(expr, doc, XPathConstants.NODESET);
        List<Recipe> recipes = new ArrayList<>(nodes.getLength());
        for (int i = 0; i < nodes.getLength(); i++) {
            recipes.add(recipeFromElement(xp, (Element) nodes.item(i)));
        }
        return new FilterResult(expr, recipes);
    }

    private static int nextRecipeId(org.w3c.dom.Document doc) throws Exception {
        XPath xp = newXPath();
        NodeList nodes = (NodeList) xp.evaluate("/recipeRecommendationInput/recipes/recipe/@id", doc, XPathConstants.NODESET);
        int max = 0;
        for (int i = 0; i < nodes.getLength(); i++) {
            String v = nodes.item(i).getTextContent().trim();
            try {
                max = Math.max(max, Integer.parseInt(v));
            } catch (NumberFormatException ignored) {}
        }
        return max + 1;
    }

    private static void appendText(org.w3c.dom.Document xml, Element parent, String name, String value) {
        Element el = xml.createElement(name);
        el.appendChild(xml.createTextNode(value));
        parent.appendChild(el);
    }

    private static List<String> validateRecipeForm(Map<String, String> form) {
        List<String> errors = new ArrayList<>();
        String title = Optional.ofNullable(form.get("title")).orElse("").trim();
        String c1 = normalizeEnum(form.get("cuisine1"), CUISINES);
        String c2 = normalizeEnum(form.get("cuisine2"), CUISINES);
        String diff = normalizeEnum(form.get("difficulty"), DIFFICULTIES);
        String url = Optional.ofNullable(form.get("sourceUrl")).orElse("").trim();

        if (title.isBlank()) errors.add("Title is required.");
        if (title.length() > 120) errors.add("Title is too long (max 120 characters).");
        if (c1.isBlank()) errors.add("Cuisine #1 must be selected.");
        if (c2.isBlank()) errors.add("Cuisine #2 must be selected.");
        if (!c1.isBlank() && c1.equals(c2)) errors.add("Cuisine #1 and Cuisine #2 must be different.");
        if (diff.isBlank()) errors.add("Difficulty must be selected.");
        if (!url.isBlank() && !(url.startsWith("http://") || url.startsWith("https://"))) {
            errors.add("Source URL must start with http:// or https:// (or be empty).");
        }
        return errors;
    }

    private static List<String> validateUserForm(Map<String, String> form) {
        List<String> errors = new ArrayList<>();
        String name = Optional.ofNullable(form.get("name")).orElse("").trim();
        String surname = Optional.ofNullable(form.get("surname")).orElse("").trim();
        String skill = normalizeEnum(form.get("cookingSkillLevel"), DIFFICULTIES);
        String pref = normalizeEnum(form.get("preferredCuisineType"), CUISINES);

        if (name.isBlank()) errors.add("Name is required.");
        if (surname.isBlank()) errors.add("Surname is required.");
        if (name.length() > 60) errors.add("Name is too long (max 60 characters).");
        if (surname.length() > 60) errors.add("Surname is too long (max 60 characters).");
        if (skill.isBlank()) errors.add("Cooking skill level must be selected.");
        if (pref.isBlank()) errors.add("Preferred cuisine type must be selected.");
        return errors;
    }

    private static Map<String, String> userToMap(User u) {
        Map<String, String> m = new HashMap<>();
        m.put("name", u.name());
        m.put("surname", u.surname());
        m.put("cookingSkillLevel", u.cookingSkillLevel());
        m.put("preferredCuisineType", u.preferredCuisineType());
        return m;
    }

    private static Map<String, String> readForm(HttpExchange ex) throws IOException {
        String body;
        try (InputStream is = ex.getRequestBody()) {
            body = new String(is.readAllBytes(), StandardCharsets.UTF_8);
        }
        Map<String, String> out = new HashMap<>();
        if (body.isBlank()) return out;
        for (String part : body.split("&")) {
            int eq = part.indexOf('=');
            String k = eq >= 0 ? part.substring(0, eq) : part;
            String v = eq >= 0 ? part.substring(eq + 1) : "";
            out.put(urlDecode(k), urlDecode(v));
        }
        return out;
    }

    private static String transformWithXsl(org.w3c.dom.Document doc, File xslFile, Map<String, String> params) throws Exception {
        if (!xslFile.exists()) {
            throw new IllegalStateException("XSL not found at: " + xslFile.getAbsolutePath());
        }
        TransformerFactory tf = TransformerFactory.newInstance();
        Transformer t = tf.newTransformer(new StreamSource(xslFile));
        for (Map.Entry<String, String> e : params.entrySet()) {
            t.setParameter(e.getKey(), e.getValue());
        }
        t.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        t.transform(new DOMSource(doc), new StreamResult(baos));
        return baos.toString(StandardCharsets.UTF_8);
    }

    private static String renderIndex(AppState s, String cuisine, String difficulty, String search, FilterResult fr) throws Exception {
        StringBuilder sb = new StringBuilder(32_000);
        sb.append("<!doctype html><html lang=\"en\"><head>")
                .append("<meta charset=\"utf-8\"/>")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
                .append("<title>Autumn Recipe Recommender</title>")
                .append("<link rel=\"stylesheet\" href=\"/assets/styles.css\"/>")
                .append("</head><body>");

        sb.append("<div class=\"bg-leaves\" aria-hidden=\"true\"></div>");
        sb.append(FLOATING_LEAVES_HTML);
        sb.append(FLOATING_LEAVES_HTML);

        sb.append("<header class=\"topbar\">")
                .append("<div class=\"brand\">")
                .append("<div class=\"brand__icon\" aria-hidden=\"true\">")
                .append(LEAF_SVG)
                .append("</div>")
                .append("<div>")
                .append("<div class=\"brand__title\">Autumn Recipe Recommender</div>")
                .append("<div class=\"brand__subtitle\">Recipes from XML</div>")
                .append("</div>")
                .append("</div>")
                .append("<div class=\"top-actions\">")
                .append("<details class=\"menu\">")
                .append("<summary class=\"btn btn--ghost btn--pill\">Menu</summary>")
                .append("<div class=\"menu__panel\">")
                .append("<a class=\"menu__item\" href=\"/add-recipe\">Add recipe</a>")
                .append("<a class=\"menu__item\" href=\"/add-user\">Edit user</a>")
                .append("<a class=\"menu__item\" href=\"/recommend/skill\">Recommend (skill)</a>")
                .append("<a class=\"menu__item\" href=\"/recommend/skill-cuisine\">Recommend (skill + cuisine)</a>")
                .append("<a class=\"menu__item\" href=\"/recipes-xsl\">Recipes (XSL view)</a>")
                .append("</div>")
                .append("</details>")
                .append("<form method=\"post\" action=\"/reload\" class=\"reload\">")
                .append("<button type=\"submit\" class=\"btn btn--ghost btn--pill\">Reload</button>")
                .append("</form>")
                .append("</div>")
                .append("</header>");

        sb.append("<main class=\"container\">");

        sb.append("<section class=\"card card--hero\">")
                .append("<div class=\"hero\">")
                .append("<div class=\"hero__left\">")
                .append("<div class=\"hero__label\">Current user</div>")
                .append("<div class=\"hero__name\">").append(escape(s.user().name())).append(" ").append(escape(s.user().surname())).append("</div>")
                .append("<div class=\"hero__meta\">")
                .append("<span class=\"pill\">Skill: ").append(escape(s.user().cookingSkillLevel())).append("</span>")
                .append("<span class=\"pill\">Preferred: ").append(escape(s.user().preferredCuisineType())).append("</span>")
                .append("</div>")
                .append("</div>")
                .append("<div class=\"hero__right\">")
                .append("<div class=\"stat\"><div class=\"stat__num\">").append(s.recipes().size()).append("</div><div class=\"stat__lbl\">recipes loaded</div></div>")
                .append("<div class=\"stat\"><div class=\"stat__num\">").append(fr.recipes().size()).append("</div><div class=\"stat__lbl\">matched</div></div>")
                .append("</div>")
                .append("</div>")
                .append("<div class=\"hero__foot\">")
                .append("<div class=\"small\">Generated: ").append(escape(s.generatedAt())).append(" • Seed: ").append(escape(s.seed())).append("</div>");
        if (!s.sourceCollection().isBlank()) {
            sb.append("<div class=\"small\">Source collection: <a href=\"").append(escape(s.sourceCollection())).append("\" target=\"_blank\" rel=\"noreferrer\">")
                    .append(escape(s.sourceCollection())).append("</a></div>");
        }
        sb.append("</div>")
                .append("</section>");

        sb.append("<section class=\"card\">")
                .append("<div class=\"card__head\">")
                .append("<div><div class=\"card__title\">Browse recipes</div><div class=\"card__sub\">Filters are applied using an XPath expression.</div></div>")
                .append("</div>");

        sb.append("<form method=\"get\" action=\"/\" class=\"filters\">");

        sb.append("<label class=\"field\"><span class=\"field__lbl\">Cuisine</span><select name=\"cuisine\">")
                .append("<option value=\"\">Any</option>");
        for (String c : CUISINES) {
            sb.append("<option value=\"").append(escape(c)).append("\"");
            if (c.equals(cuisine)) sb.append(" selected");
            sb.append(">").append(escape(c)).append("</option>");
        }
        sb.append("</select></label>");

        sb.append("<label class=\"field\"><span class=\"field__lbl\">Difficulty</span><select name=\"difficulty\">")
                .append("<option value=\"\">Any</option>");
        for (String d : DIFFICULTIES) {
            sb.append("<option value=\"").append(escape(d)).append("\"");
            if (d.equals(difficulty)) sb.append(" selected");
            sb.append(">").append(escape(d)).append("</option>");
        }
        sb.append("</select></label>");

        sb.append("<label class=\"field field--grow\"><span class=\"field__lbl\">Search title</span>")
                .append("<input name=\"search\" value=\"").append(escape(search)).append("\" placeholder=\"e.g. pumpkin, soup, pasta\"/></label>");

        sb.append("<div class=\"actions\">")
                .append("<button class=\"btn\" type=\"submit\">Apply</button>")
                .append("<a class=\"btn btn--ghost\" href=\"/\">Reset</a>")
                .append("</div>");
        sb.append("</form>");

        sb.append("<div class=\"xpath\">")
                .append("<div class=\"xpath__lbl\">XPath used</div>")
                .append("<code>").append(escape(fr.xpathExpression())).append("</code>")
                .append("</div>");

        sb.append("<div class=\"grid\">");
        for (Recipe r : fr.recipes()) {
            sb.append("<article class=\"recipe\">")
                    .append("<div class=\"recipe__top\">")
                    .append("<div class=\"recipe__id\">#").append(r.id()).append("</div>")
                    .append("<div class=\"recipe__title\">").append(escape(r.title())).append("</div>")
                    .append("</div>")
                    .append("<div class=\"recipe__meta\">")
                    .append("<span class=\"tag tag--cuisine\">").append(escape(r.cuisineType1())).append("</span>")
                    .append("<span class=\"tag tag--cuisine\">").append(escape(r.cuisineType2())).append("</span>")
                    .append("<span class=\"tag tag--diff\">").append(escape(r.difficultyLevel())).append("</span>")
                    .append("</div>");
            if (!r.sourceUrl().isBlank()) {
                sb.append("<div class=\"recipe__link\"><a href=\"").append(escape(r.sourceUrl()))
                        .append("\" target=\"_blank\" rel=\"noreferrer\">Open recipe</a></div>");
            }
            sb.append("</article>");
        }
        sb.append("</div>");

        sb.append("</section>");

        sb.append("<footer class=\"footer\">")
                .append("<div>XML path: <code>").append(escape(s.xmlPath())).append("</code></div>")
                .append("<div>XSD path: <code>").append(escape(s.xsdPath())).append("</code></div>")
                .append("<div class=\"small\">Last loaded: ").append(escape(s.loadedAt().toString())).append("</div>")
                .append("</footer>");

        sb.append("</main></body></html>");
        return sb.toString();
    }

    private static String renderRecipeDetails(AppState s, Recipe r) {
        StringBuilder sb = new StringBuilder(8000);
        sb.append("<!doctype html><html lang=\"en\"><head>")
                .append("<meta charset=\"utf-8\"/>")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
                .append("<title>Recipe #").append(r.id()).append("</title>")
                .append("<link rel=\"stylesheet\" href=\"/assets/styles.css\"/>")
                .append("</head><body>");
        sb.append("<div class=\"bg-leaves\" aria-hidden=\"true\"></div>");
        sb.append("<header class=\"topbar\"><div class=\"brand\">")
                .append("<div class=\"brand__icon\" aria-hidden=\"true\">").append(LEAF_SVG).append("</div>")
                .append("<div><div class=\"brand__title\">Recipe details</div>")
                .append("<div class=\"brand__subtitle\">Loaded from XML</div></div></div>")
                .append("<div class=\"top-actions\">")
                .append("<a class=\"btn btn--ghost btn--pill\" href=\"/\">Home</a>")
                .append("<details class=\"menu\">")
                .append("<summary class=\"btn btn--ghost btn--pill\">More</summary>")
                .append("<div class=\"menu__panel\">")
                .append("<a class=\"menu__item\" href=\"/recipes-xsl\">Recipes (XSL view)</a>")
                .append("<a class=\"menu__item\" href=\"/add-recipe\">Add recipe</a>")
                .append("<a class=\"menu__item\" href=\"/add-user\">Edit user</a>")
                .append("</div>")
                .append("</details>")
                .append("</div>")
                .append("</header>");

        sb.append("<main class=\"container\">");
        sb.append("<section class=\"card\">")
                .append("<div class=\"card__title\">#").append(r.id()).append(" — ").append(escape(r.title())).append("</div>")
                .append("<div class=\"recipe__meta\" style=\"margin-top:12px;\">")
                .append("<span class=\"tag tag--cuisine\">").append(escape(r.cuisineType1())).append("</span>")
                .append("<span class=\"tag tag--cuisine\">").append(escape(r.cuisineType2())).append("</span>")
                .append("<span class=\"tag tag--diff\">").append(escape(r.difficultyLevel())).append("</span>")
                .append("</div>");
        if (!r.sourceUrl().isBlank()) {
            sb.append("<p style=\"margin-top:14px;\"><a href=\"").append(escape(r.sourceUrl()))
                    .append("\" target=\"_blank\" rel=\"noreferrer\">Open source recipe</a></p>");
        }
        sb.append("<p style=\"margin-top:16px;\"><a class=\"btn btn--ghost\" href=\"/\">Back</a></p>");
        sb.append("</section>");

        sb.append("<footer class=\"footer\">")
                .append("<div>User: ").append(escape(s.user().name())).append(" ").append(escape(s.user().surname()))
                .append(" • Skill: ").append(escape(s.user().cookingSkillLevel()))
                .append(" • Preferred: ").append(escape(s.user().preferredCuisineType()))
                .append("</div>")
                .append("</footer>");

        sb.append("</main></body></html>");
        return sb.toString();
    }

    private static String renderRecommendations(AppState s, String title, FilterResult fr) {
        StringBuilder sb = new StringBuilder(10_000);
        sb.append("<!doctype html><html lang=\"en\"><head>")
                .append("<meta charset=\"utf-8\"/>")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
                .append("<title>").append(escape(title)).append("</title>")
                .append("<link rel=\"stylesheet\" href=\"/assets/styles.css\"/>")
                .append("</head><body>");
        sb.append("<div class=\"bg-leaves\" aria-hidden=\"true\"></div>");
        sb.append("<header class=\"topbar\"><div class=\"brand\">")
                .append("<div class=\"brand__icon\" aria-hidden=\"true\">").append(LEAF_SVG).append("</div>")
                .append("<div><div class=\"brand__title\">").append(escape(title)).append("</div>")
                .append("<div class=\"brand__subtitle\">Computed with XPath from the XML in memory</div></div></div>")
                .append("<div class=\"top-actions\">")
                .append("<a class=\"btn btn--ghost\" href=\"/\">Home</a>")
                .append("<a class=\"btn btn--ghost\" href=\"/recipes-xsl\">XSL view</a>")
                .append("</div>")
                .append("</header>");

        sb.append("<main class=\"container\">");
        sb.append("<section class=\"card\">")
                .append("<div class=\"card__head\"><div>")
                .append("<div class=\"card__title\">Matched recipes: ").append(fr.recipes().size()).append("</div>")
                .append("<div class=\"card__sub\">User: ").append(escape(s.user().name())).append(" ").append(escape(s.user().surname()))
                .append(" • Skill: ").append(escape(s.user().cookingSkillLevel()))
                .append(" • Preferred: ").append(escape(s.user().preferredCuisineType()))
                .append("</div></div></div>");
        sb.append("<div class=\"xpath\"><div class=\"xpath__lbl\">XPath used</div><code>").append(escape(fr.xpathExpression())).append("</code></div>");

        sb.append("<div class=\"grid\">");
        for (Recipe r : fr.recipes()) {
            sb.append("<article class=\"recipe\">")
                    .append("<div class=\"recipe__top\">")
                    .append("<div class=\"recipe__id\">#").append(r.id()).append("</div>")
                    .append("<div class=\"recipe__title\">").append(escape(r.title())).append("</div>")
                    .append("</div>")
                    .append("<div class=\"recipe__meta\">")
                    .append("<span class=\"tag tag--cuisine\">").append(escape(r.cuisineType1())).append("</span>")
                    .append("<span class=\"tag tag--cuisine\">").append(escape(r.cuisineType2())).append("</span>")
                    .append("<span class=\"tag tag--diff\">").append(escape(r.difficultyLevel())).append("</span>")
                    .append("</div>")
                    .append("<div class=\"recipe__link\"><a href=\"/recipe?id=").append(r.id()).append("\">Details</a></div>")
                    .append("</article>");
        }
        sb.append("</div></section></main></body></html>");
        return sb.toString();
    }

    private static String renderAddRecipeForm(AppState s, List<String> errors, Map<String, String> values) {
        String title = escape(values.getOrDefault("title", ""));
        String c1 = values.getOrDefault("cuisine1", "");
        String c2 = values.getOrDefault("cuisine2", "");
        String diff = values.getOrDefault("difficulty", "");
        String url = escape(values.getOrDefault("sourceUrl", ""));

        StringBuilder sb = new StringBuilder(12_000);
        sb.append("<!doctype html><html lang=\"en\"><head>")
                .append("<meta charset=\"utf-8\"/>")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
                .append("<title>Add recipe</title>")
                .append("<link rel=\"stylesheet\" href=\"/assets/styles.css\"/>")
                .append("</head><body>");
        sb.append("<div class=\"bg-leaves\" aria-hidden=\"true\"></div>");
        sb.append("<header class=\"topbar\"><div class=\"brand\">")
                .append("<div class=\"brand__icon\" aria-hidden=\"true\">").append(LEAF_SVG).append("</div>")
                .append("<div><div class=\"brand__title\">Add a recipe</div>")
                .append("<div class=\"brand__subtitle\">Saved to XML (in memory) then validated with XSD</div></div></div>")
                .append("<div class=\"top-actions\">")
                .append("<a class=\"btn btn--ghost\" href=\"/\">Home</a>")
                .append("</div>")
                .append("</header>");

        sb.append("<main class=\"container\"><section class=\"card\">");
        if (!errors.isEmpty()) {
            sb.append("<div class=\"card__sub\" style=\"color:#ffd7c2;\">Please fix:</div><ul class=\"small\">");
            for (String e : errors) sb.append("<li>").append(escape(e)).append("</li>");
            sb.append("</ul>");
        }

        sb.append("<form method=\"post\" action=\"/add-recipe\" class=\"filters\">")
                .append("<label class=\"field field--grow\"><span class=\"field__lbl\">Title</span>")
                .append("<input name=\"title\" value=\"").append(title).append("\" required maxlength=\"120\"/></label>")
                .append("<label class=\"field\"><span class=\"field__lbl\">Cuisine #1</span><select name=\"cuisine1\" required>")
                .append("<option value=\"\">Select</option>");
        for (String c : CUISINES) {
            sb.append("<option value=\"").append(escape(c)).append("\"");
            if (c.equalsIgnoreCase(c1)) sb.append(" selected");
            sb.append(">").append(escape(c)).append("</option>");
        }
        sb.append("</select></label>");

        sb.append("<label class=\"field\"><span class=\"field__lbl\">Cuisine #2</span><select name=\"cuisine2\" required>")
                .append("<option value=\"\">Select</option>");
        for (String c : CUISINES) {
            sb.append("<option value=\"").append(escape(c)).append("\"");
            if (c.equalsIgnoreCase(c2)) sb.append(" selected");
            sb.append(">").append(escape(c)).append("</option>");
        }
        sb.append("</select></label>");

        sb.append("<label class=\"field\"><span class=\"field__lbl\">Difficulty</span><select name=\"difficulty\" required>")
                .append("<option value=\"\">Select</option>");
        for (String d : DIFFICULTIES) {
            sb.append("<option value=\"").append(escape(d)).append("\"");
            if (d.equalsIgnoreCase(diff)) sb.append(" selected");
            sb.append(">").append(escape(d)).append("</option>");
        }
        sb.append("</select></label>");

        sb.append("<label class=\"field field--grow\"><span class=\"field__lbl\">Source URL (optional)</span>")
                .append("<input name=\"sourceUrl\" value=\"").append(url).append("\" placeholder=\"https://...\"/></label>")
                .append("<div class=\"actions\">")
                .append("<button class=\"btn\" type=\"submit\">Save recipe</button>")
                .append("<a class=\"btn btn--ghost\" href=\"/\">Cancel</a>")
                .append("</div>")
                .append("</form>");

        sb.append("<div class=\"small\" style=\"margin-top:12px; color:#dbcdbf;\">Current recipes loaded: ")
                .append(s.recipes().size()).append("</div>");
        sb.append("</section></main></body></html>");
        return sb.toString();
    }

    private static String renderUserForm(AppState s, List<String> errors, Map<String, String> values) {
        String name = escape(values.getOrDefault("name", ""));
        String surname = escape(values.getOrDefault("surname", ""));
        String skill = values.getOrDefault("cookingSkillLevel", "");
        String pref = values.getOrDefault("preferredCuisineType", "");

        StringBuilder sb = new StringBuilder(10_000);
        sb.append("<!doctype html><html lang=\"en\"><head>")
                .append("<meta charset=\"utf-8\"/>")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
                .append("<title>Edit user</title>")
                .append("<link rel=\"stylesheet\" href=\"/assets/styles.css\"/>")
                .append("</head><body>");
        sb.append("<div class=\"bg-leaves\" aria-hidden=\"true\"></div>");
        sb.append("<header class=\"topbar\"><div class=\"brand\">")
                .append("<div class=\"brand__icon\" aria-hidden=\"true\">").append(LEAF_SVG).append("</div>")
                .append("<div><div class=\"brand__title\">Edit user (first user in XML)</div>")
                .append("<div class=\"brand__subtitle\">Saved to XML then validated with XSD</div></div></div>")
                .append("<div class=\"top-actions\">")
                .append("<a class=\"btn btn--ghost\" href=\"/\">Home</a>")
                .append("</div>")
                .append("</header>");

        sb.append("<main class=\"container\"><section class=\"card\">");
        if (!errors.isEmpty()) {
            sb.append("<div class=\"card__sub\" style=\"color:#ffd7c2;\">Please fix:</div><ul class=\"small\">");
            for (String e : errors) sb.append("<li>").append(escape(e)).append("</li>");
            sb.append("</ul>");
        }

        sb.append("<form method=\"post\" action=\"/add-user\" class=\"filters\">")
                .append("<label class=\"field\"><span class=\"field__lbl\">Name</span>")
                .append("<input name=\"name\" value=\"").append(name).append("\" required maxlength=\"60\"/></label>")
                .append("<label class=\"field\"><span class=\"field__lbl\">Surname</span>")
                .append("<input name=\"surname\" value=\"").append(surname).append("\" required maxlength=\"60\"/></label>")
                .append("<label class=\"field\"><span class=\"field__lbl\">Cooking skill level</span><select name=\"cookingSkillLevel\" required>")
                .append("<option value=\"\">Select</option>");
        for (String d : DIFFICULTIES) {
            sb.append("<option value=\"").append(escape(d)).append("\"");
            if (d.equalsIgnoreCase(skill)) sb.append(" selected");
            sb.append(">").append(escape(d)).append("</option>");
        }
        sb.append("</select></label>");

        sb.append("<label class=\"field\"><span class=\"field__lbl\">Preferred cuisine</span><select name=\"preferredCuisineType\" required>")
                .append("<option value=\"\">Select</option>");
        for (String c : CUISINES) {
            sb.append("<option value=\"").append(escape(c)).append("\"");
            if (c.equalsIgnoreCase(pref)) sb.append(" selected");
            sb.append(">").append(escape(c)).append("</option>");
        }
        sb.append("</select></label>");

        sb.append("<div class=\"actions\">")
                .append("<button class=\"btn\" type=\"submit\">Save user</button>")
                .append("<a class=\"btn btn--ghost\" href=\"/\">Cancel</a>")
                .append("</div>")
                .append("</form>");

        sb.append("<div class=\"small\" style=\"margin-top:12px; color:#dbcdbf;\">Current user: ")
                .append(escape(s.user().name())).append(" ").append(escape(s.user().surname()))
                .append("</div>");
        sb.append("</section></main></body></html>");
        return sb.toString();
    }

    private static String renderSimplePage(String title, String bodyHtml) {
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"/>" +
                "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>" +
                "<title>" + escape(title) + "</title>" +
                "<link rel=\"stylesheet\" href=\"/assets/styles.css\"/>" +
                "</head><body><div class=\"bg-leaves\" aria-hidden=\"true\"></div>" +
                "<main class=\"container\"><section class=\"card\">" +
                "<div class=\"card__title\">" + escape(title) + "</div>" +
                bodyHtml +
                "<p style=\"margin-top:16px;\"><a class=\"btn btn--ghost\" href=\"/\">Home</a></p>" +
                "</section></main></body></html>";
    }

    private static String renderError(Exception e) {
        String msg = escape(e.toString());
        StringBuilder sb = new StringBuilder(1200);
        sb.append("<!doctype html>")
                .append("<html lang=\"en\">")
                .append("<head>")
                .append("<meta charset=\"utf-8\"/>")
                .append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\"/>")
                .append("<title>Recipe UI - Error</title>")
                .append("<link rel=\"stylesheet\" href=\"/assets/styles.css\"/>")
                .append("</head>")
                .append("<body>")
                .append("<div class=\"bg-leaves\" aria-hidden=\"true\"></div>")
                .append("<main class=\"container\">")
                .append("<section class=\"card\">")
                .append("<div class=\"card__title\">Something went wrong</div>")
                .append("<p class=\"small\">").append(msg).append("</p>")
                .append("<p><a class=\"btn btn--ghost\" href=\"/\">Back</a></p>")
                .append("</section>")
                .append("</main>")
                .append("</body>")
                .append("</html>");
        return sb.toString();
    }

    private static void redirect(HttpExchange ex, String location) throws IOException {
        Headers h = ex.getResponseHeaders();
        h.set("Location", location);
        ex.sendResponseHeaders(303, -1);
        ex.close();
    }

    private static void sendText(HttpExchange ex, int code, String text) throws IOException {
        byte[] b = text.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/plain; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    private static void sendHtml(HttpExchange ex, int code, String html) throws IOException {
        byte[] b = html.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.sendResponseHeaders(code, b.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(b);
        }
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) return Collections.emptyMap();
        Map<String, String> out = new LinkedHashMap<>();
        String[] pairs = rawQuery.split("&");
        for (String p : pairs) {
            int eq = p.indexOf('=');
            String k = eq >= 0 ? p.substring(0, eq) : p;
            String v = eq >= 0 ? p.substring(eq + 1) : "";
            k = urlDecode(k);
            v = urlDecode(v);
            if (!k.isBlank()) out.put(k, v);
        }
        return out;
    }

    private static String urlDecode(String s) {
        try {
            return URLDecoder.decode(s, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return s;
        }
    }

    private static String normalizeEnum(String v, List<String> allowed) {
        if (v == null) return "";
        String trimmed = v.trim();
        if (trimmed.isBlank()) return "";
        for (String a : allowed) {
            if (a.equalsIgnoreCase(trimmed)) return a;
        }
        return "";
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private record FilterResult(String xpathExpression, List<Recipe> recipes) {}
    private record Recipe(int id, String title, String cuisineType1, String cuisineType2, String difficultyLevel, String sourceUrl) {}
    private record User(String name, String surname, String cookingSkillLevel, String preferredCuisineType) {}
    private record AppState(
            org.w3c.dom.Document xmlDoc,
            String xmlPath,
            String xsdPath,
            User user,
            List<Recipe> recipes,
            String generatedAt,
            String seed,
            String sourceCollection,
            Instant loadedAt
    ) {}

    private static final String LEAF_SVG = """
            <svg viewBox="0 0 24 24" width="24" height="24" fill="none" xmlns="http://www.w3.org/2000/svg">
              <path d="M20 3c-7 1-12 6-13 13-0.5 3.5 1 5 3 5 1.6 0 2.8-1 3.6-2.2 1.7-2.6 2.1-6.1 6.4-15.8Z"
                    fill="currentColor" opacity="0.9"/>
              <path d="M8 21c2-5 6-9 11-12" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" opacity="0.9"/>
            </svg>
            """;

    private static final String FLOATING_LEAVES_HTML = """
            <div class="float-leaves" aria-hidden="true">
              <span class="leaf leaf--1"></span>
              <span class="leaf leaf--2"></span>
              <span class="leaf leaf--3"></span>
              <span class="leaf leaf--4"></span>
              <span class="leaf leaf--5"></span>
              <span class="leaf leaf--6"></span>
              <span class="leaf leaf--7"></span>
              <span class="leaf leaf--8"></span>
            </div>
            """;

    private static final String AUTUMN_CSS = """
            :root{
              --bg0:#1a1010;
              --bg1:#2a1412;
              --card:#2b1715cc;
              --card2:#2e1916f2;
              --text:#fff4f0;
              --muted:#ead6cf;
              --accent:#e63946;   /* warm red */
              --accent2:#f2c14e;  /* warm yellow */
              --accent3:#ff6fae;  /* soft girly pink */
              --leaf1:#e63946;
              --leaf2:#f77f00;
              --leaf3:#f2c14e;
              --leaf4:#ffd6a5;
              --border:#ffffff22;
              --shadow: 0 18px 45px #00000066;
              --radius: 18px;
            }
            *{box-sizing:border-box}
            html,body{height:100%}
            body{
              margin:0;
              color:var(--text);
              font: 14px/1.45 ui-sans-serif, system-ui, -apple-system, Segoe UI, Roboto, Arial;
              background:
                radial-gradient(900px 600px at 18% 0%, #4a1f1a 0%, var(--bg0) 55%, #0d0707 100%),
                radial-gradient(700px 500px at 90% 10%, #f2c14e1a 0%, transparent 60%);
              overflow-x:hidden;
            }
            a{color:var(--accent2); text-decoration:none}
            a:hover{text-decoration:underline}
            code{font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, "Liberation Mono", monospace}
            .container{width:min(1100px, calc(100% - 32px)); margin: 18px auto 40px; position:relative; z-index:1}
            .topbar{
              position: sticky; top:0; z-index:5;
              display:flex; align-items:center; justify-content:space-between;
              padding: 14px 16px;
              background: linear-gradient(90deg, #2a1911f8, #1d120df8);
              border-bottom: 1px solid var(--border);
              backdrop-filter: blur(10px);
            }
            .top-actions{display:flex; gap:10px; align-items:center; flex-wrap:wrap}
            .menu{position:relative}
            .menu > summary{list-style:none}
            .menu > summary::-webkit-details-marker{display:none}
            .menu[open] > summary{border-color:#ffffff33}
            .menu__panel{
              position:absolute; right:0; top: calc(100% + 10px);
              min-width: 220px;
              padding: 10px;
              border-radius: 16px;
              background: linear-gradient(180deg, #2d1513f2, #1b0e0df2);
              border:1px solid #ffffff22;
              box-shadow: 0 18px 55px #00000088;
            }
            .menu__item{
              display:block;
              padding: 10px 10px;
              border-radius: 12px;
              border:1px solid transparent;
              color: var(--text);
              text-decoration:none;
              font-weight: 800;
              font-size: 12px;
              letter-spacing: 0.2px;
            }
            .menu__item:hover{
              background:#ffffff10;
              border-color:#ffffff22;
              text-decoration:none;
            }
            .brand{display:flex; gap:12px; align-items:center}
            .brand__icon{
              width:40px; height:40px; border-radius: 14px;
              display:grid; place-items:center;
              background: linear-gradient(135deg, var(--accent3), var(--accent), var(--accent2));
              box-shadow: 0 10px 25px #00000055;
              color:#1a120d;
            }
            .brand__title{font-weight:950; letter-spacing:0.2px}
            .brand__subtitle{color:var(--muted); font-size:12px}
            .card{
              background: linear-gradient(180deg, var(--card), var(--card2));
              border: 1px solid var(--border);
              box-shadow: var(--shadow);
              border-radius: var(--radius);
              padding: 16px;
              margin: 14px 0;
            }
            .card--hero{padding:18px}
            .card__head{display:flex; justify-content:space-between; gap:12px; align-items:flex-end; margin-bottom:12px}
            .card__title{font-size:18px; font-weight:800}
            .card__sub{color:var(--muted); font-size:12px}
            .hero{display:flex; gap:16px; align-items:stretch; justify-content:space-between; flex-wrap:wrap}
            .hero__label{color:var(--muted); font-size:12px}
            .hero__name{font-size:22px; font-weight:900; margin-top:2px}
            .hero__meta{display:flex; gap:8px; flex-wrap:wrap; margin-top:8px}
            .pill{
              padding:6px 10px; border-radius:999px;
              background:#ffffff10; border:1px solid #ffffff1a;
              color:var(--text);
            }
            .hero__right{display:flex; gap:12px; align-items:center}
            .stat{
              width:130px;
              padding:12px 12px;
              border-radius: 16px;
              background: radial-gradient(240px 120px at 20% 0%, #ff8a3d22, #ffffff08);
              border:1px solid #ffffff1a;
            }
            .stat__num{font-size:24px; font-weight:900}
            .stat__lbl{color:var(--muted); font-size:12px}
            .hero__foot{display:flex; gap:14px; justify-content:space-between; flex-wrap:wrap; margin-top:14px; padding-top:12px; border-top:1px dashed #ffffff24}
            .filters{
              display:flex; gap:12px; flex-wrap:wrap; align-items:flex-end;
              padding: 10px 10px 4px;
              border-radius: 14px;
              background:#0000001f;
              border:1px solid #ffffff12;
            }
            .field{display:flex; flex-direction:column; gap:6px; min-width:180px}
            .field--grow{flex:1; min-width:220px}
            .field__lbl{color:var(--muted); font-size:12px}
            select,input{
              padding: 10px 12px;
              border-radius: 12px;
              border:1px solid #ffffff1f;
              background:#120c09cc;
              color:var(--text);
              outline:none;
            }
            select:focus,input:focus{border-color:#ff8a3d66; box-shadow: 0 0 0 4px #ff8a3d22}
            .actions{display:flex; gap:10px; align-items:center}
            .btn{
              padding: 10px 14px;
              border-radius: 12px;
              border:1px solid #ffffff1f;
              background: linear-gradient(135deg, var(--accent2), var(--accent), var(--accent3));
              color: #1a0b0b;
              font-weight:800;
              cursor:pointer;
            }
            .btn:hover{filter:brightness(1.04)}
            .btn--ghost{
              background:#ffffff10;
              color:var(--text);
              border:1px solid #ffffff1f;
              text-decoration:none;
              display:inline-flex;
              align-items:center;
              justify-content:center;
            }
            .btn--pill{border-radius:999px; padding: 9px 13px}
            .xpath{
              margin-top:12px;
              padding: 10px 12px;
              border-radius: 14px;
              background:#0f0a082e;
              border:1px solid #ffffff12;
              overflow:auto;
            }
            .xpath__lbl{color:var(--muted); font-size:12px; margin-bottom:6px}
            .grid{
              margin-top:14px;
              display:grid;
              grid-template-columns: repeat(3, minmax(0, 1fr));
              gap:12px;
            }
            .recipe{
              border-radius: 16px;
              padding: 12px;
              border: 1px solid #ffffff14;
              background: radial-gradient(300px 160px at 20% 0%, #f2c14e14, #ffffff08);
              position:relative;
              overflow:hidden;
            }
            .recipe:before{
              content:"";
              position:absolute; inset:-2px;
              background: linear-gradient(135deg, #ff8a3d12, #81b29a10, #f2c14e12);
              filter: blur(18px);
              z-index:0;
            }
            .recipe > *{position:relative; z-index:1}
            .recipe__top{display:flex; gap:10px; align-items:baseline}
            .recipe__id{color:var(--muted); font-weight:800; font-size:12px}
            .recipe__title{font-weight:900; font-size:15px}
            .recipe__meta{display:flex; gap:8px; flex-wrap:wrap; margin-top:10px}
            .tag{
              padding: 6px 10px; border-radius:999px;
              border:1px solid #ffffff1a;
              background:#ffffff10;
              font-weight:700;
              font-size:12px;
            }
            .tag--cuisine{color: #ffe6d6}
            .tag--diff{color:#fff3cf; border-color:#f2c14e33}
            .recipe__link{margin-top:10px}
            .footer{color:var(--muted); font-size:12px; display:grid; gap:6px}
            .small{color:var(--muted); font-size:12px}
            .bg-leaves{
              position:fixed; inset:0;
              background-image:
                radial-gradient(circle at 10% 18%, #e6394630 0 18%, transparent 19%),
                radial-gradient(circle at 88% 16%, #f2c14e2a 0 16%, transparent 17%),
                radial-gradient(circle at 20% 78%, #ff6fae22 0 20%, transparent 21%),
                radial-gradient(circle at 76% 84%, #f77f0022 0 18%, transparent 19%);
              opacity:0.55;
              pointer-events:none;
              z-index:0;
            }
            .bg-leaves:before,
            .bg-leaves:after{
              content:"";
              position:absolute;
              inset:-40px;
              background-repeat: repeat;
              background-size: 140px 140px;
              opacity:0.22;
              filter: blur(0.2px);
            }
            .bg-leaves:before{
              background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='140' height='140' viewBox='0 0 140 140'%3E%3Cpath d='M104 18c-30 6-51 27-57 57-3 16 3 27 16 27 9 0 16-5 20-12 10-17 13-39 21-72Z' fill='%23f2c14e' fill-opacity='0.55'/%3E%3Cpath d='M52 108c8-18 25-35 49-47' stroke='%23e63946' stroke-width='5' stroke-linecap='round' stroke-opacity='0.55'/%3E%3C/svg%3E");
              transform: rotate(2deg);
            }
            .bg-leaves:after{
              background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' width='140' height='140' viewBox='0 0 140 140'%3E%3Cpath d='M26 34c30 6 51 27 57 57 3 16-3 27-16 27-9 0-16-5-20-12-10-17-13-39-21-72Z' fill='%23ff6fae' fill-opacity='0.45'/%3E%3Cpath d='M88 112c-8-18-25-35-49-47' stroke='%23f77f00' stroke-width='5' stroke-linecap='round' stroke-opacity='0.45'/%3E%3C/svg%3E");
              transform: rotate(-3deg);
              mix-blend-mode: screen;
            }

            .float-leaves{
              position:fixed;
              inset:0;
              pointer-events:none;
              z-index:0;
              overflow:hidden;
            }
            .leaf{
              position:absolute;
              top:-15vh;
              width:44px;
              height:44px;
              opacity:0.75;
              background-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath d='M20 3c-7 1-12 6-13 13-.5 3.5 1 5 3 5 1.6 0 2.8-1 3.6-2.2C18.9 15.2 19.3 11.7 23.6 2Z' fill='%23f2c14e' fill-opacity='0.95'/%3E%3Cpath d='M8 21c2-5 6-9 11-12' stroke='%23e63946' stroke-width='2' stroke-linecap='round' stroke-opacity='0.85'/%3E%3C/svg%3E");
              background-size:contain;
              background-repeat:no-repeat;
              filter: drop-shadow(0 10px 20px #00000066);
              animation: fall 12s linear infinite, sway 4.2s ease-in-out infinite;
            }
            @keyframes fall{
              0%{transform: translate3d(0, -10vh, 0) rotate(0deg)}
              100%{transform: translate3d(0, 120vh, 0) rotate(360deg)}
            }
            @keyframes sway{
              0%,100%{margin-left:0}
              50%{margin-left:22px}
            }
            .leaf--1{left:6%; animation-duration: 13.5s, 4.6s; animation-delay: -2s, -1s; opacity:0.55; transform:scale(0.85)}
            .leaf--2{left:16%; animation-duration: 11.6s, 4.0s; animation-delay: -6s, -2s; opacity:0.78; transform:scale(1.05)}
            .leaf--3{left:28%; animation-duration: 14.2s, 5.2s; animation-delay: -10s, -3s; opacity:0.62; transform:scale(0.95)}
            .leaf--4{left:41%; animation-duration: 12.4s, 4.4s; animation-delay: -4s, -1.5s; opacity:0.7; transform:scale(1.1)}
            .leaf--5{left:58%; animation-duration: 15.2s, 5.0s; animation-delay: -8s, -2.8s; opacity:0.55; transform:scale(0.9)}
            .leaf--6{left:70%; animation-duration: 11.9s, 4.1s; animation-delay: -1s, -2.2s; opacity:0.8; transform:scale(1.0)}
            .leaf--7{left:82%; animation-duration: 13.1s, 4.7s; animation-delay: -9s, -3.5s; opacity:0.6; transform:scale(1.15)}
            .leaf--8{left:92%; animation-duration: 12.7s, 4.3s; animation-delay: -5s, -1.2s; opacity:0.72; transform:scale(0.88)}
            @media (max-width: 980px){
              .grid{grid-template-columns: repeat(2, minmax(0, 1fr));}
            }
            @media (max-width: 640px){
              .grid{grid-template-columns: 1fr;}
              .stat{width:140px}
            }
            """;
}

