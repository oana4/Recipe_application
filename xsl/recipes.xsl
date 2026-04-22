<?xml version="1.0" encoding="UTF-8"?>
<xsl:stylesheet xmlns:xsl="http://www.w3.org/1999/XSL/Transform" version="1.0">
  <xsl:output method="html" encoding="UTF-8" indent="yes"/>

  <!-- passed in from Java -->
  <xsl:param name="userSkill" select="''"/>

  <xsl:template match="/">
    <html>
      <head>
        <meta charset="utf-8"/>
        <meta name="viewport" content="width=device-width, initial-scale=1"/>
        <title>Recipes (XSL)</title>
        <style>
          body{font-family:system-ui,Segoe UI,Roboto,Arial; margin:0; background:#1a120d; color:#f6efe7}
          header{padding:16px 18px; background:#24160f; border-bottom:1px solid #ffffff1a}
          a{color:#f2c14e; text-decoration:none}
          a:hover{text-decoration:underline}
          .wrap{width:min(1100px, calc(100% - 32px)); margin:18px auto}
          .grid{display:grid; grid-template-columns:repeat(3, minmax(0, 1fr)); gap:12px}
          .card{border-radius:16px; padding:12px; border:1px solid #ffffff1a}
          .match{background:#f2c14e; color:#1a120d}
          .other{background:#81b29a; color:#1a120d}
          .title{font-weight:800}
          .meta{margin-top:8px; display:flex; gap:8px; flex-wrap:wrap}
          .pill{padding:6px 10px; background:#ffffff66; border-radius:999px; font-weight:700; font-size:12px}
          @media (max-width: 980px){.grid{grid-template-columns:repeat(2, minmax(0, 1fr));}}
          @media (max-width: 640px){.grid{grid-template-columns:1fr;}}
        </style>
      </head>
      <body>
        <header>
          <div class="wrap">
            <div style="font-weight:900; font-size:18px;">Recipes rendered with XSLT</div>
            <div style="opacity:0.85; font-size:12px;">Yellow = matches user's skill level, green = other</div>
            <div style="margin-top:8px; font-size:12px;">User skill: <b><xsl:value-of select="$userSkill"/></b> • <a href="/">Back to app</a></div>
          </div>
        </header>

        <div class="wrap">
          <div class="grid">
            <xsl:for-each select="/recipeRecommendationInput/recipes/recipe">
              <xsl:variable name="diff" select="difficultyLevel"/>
              <div>
                <xsl:attribute name="class">
                  <xsl:text>card </xsl:text>
                  <xsl:choose>
                    <xsl:when test="$diff = $userSkill">match</xsl:when>
                    <xsl:otherwise>other</xsl:otherwise>
                  </xsl:choose>
                </xsl:attribute>

                <div class="title">
                  <xsl:value-of select="title"/>
                </div>
                <div class="meta">
                  <span class="pill"><xsl:value-of select="cuisineTypes/cuisineType[1]"/></span>
                  <span class="pill"><xsl:value-of select="cuisineTypes/cuisineType[2]"/></span>
                  <span class="pill"><xsl:value-of select="$diff"/></span>
                </div>
                <div style="margin-top:10px; font-size:12px;">
                  <a>
                    <xsl:attribute name="href">
                      <xsl:text>/recipe?id=</xsl:text><xsl:value-of select="@id"/>
                    </xsl:attribute>
                    Details
                  </a>
                </div>
              </div>
            </xsl:for-each>
          </div>
        </div>
      </body>
    </html>
  </xsl:template>
</xsl:stylesheet>

