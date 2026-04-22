## Recipe recommender (XML + XPath + XSLT)

This is a small Java project for the Semantic Web homework.

It uses:
- **XML** as the local data file (`output/recipes.xml`)
- **DTD/XSD** to describe and validate the XML (`schema/recipes.dtd`, `schema/recipes.xsd`)
- **XPath** to filter and recommend recipes inside the web app
- **XSLT** to render the recipe list for the “XSL” requirement (`xsl/recipes.xsl`)

### What you can do in the web app
- See recipes loaded from `output/recipes.xml`
- Filter by cuisine / difficulty / title (XPath)
- Add a recipe (validates input, saves back to XML, validates with XSD)
- Edit the user (saves back to XML, validates with XSD)
- Recommendations (XPath)
- XSL view where matching difficulty is **yellow** and others are **green**




