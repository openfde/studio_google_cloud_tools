<?xml version="1.0"?>
<recipe>
    <#if mergeClient>
        <merge from="client/client-build.gradle.ftl" to="${escapeXmlAttribute(clientDir)}/build.gradle" />
        <merge from="client/AndroidManifest.xml.ftl" to="${escapeXmlAttribute(manifestDir)}/AndroidManifest.xml" />
    </#if>

    <instantiate from="build.gradle.ftl" to="${escapeXmlAttribute(projectOut)}/build.gradle" />
    <merge from="settings.gradle.ftl" to="${escapeXmlAttribute(topOut)}/settings.gradle" />

    <instantiate from="src/main/MyBean.java.ftl" to="${escapeXmlAttribute(srcOut)}/MyBean.java" />
    <instantiate from="src/main/MyEndpoint.java.ftl" to="${escapeXmlAttribute(srcOut)}/MyEndpoint.java" />

    <instantiate from="src/webapp/appengine-web.xml.ftl" to="${escapeXmlAttribute(webOut)}/WEB-INF/appengine-web.xml" />
    <instantiate from="src/webapp/index.html.ftl" to="${escapeXmlAttribute(webOut)}/index.html" />
    <instantiate from="src/webapp/web.xml.ftl" to="${escapeXmlAttribute(webOut)}/WEB-INF/web.xml" />
    <instantiate from="src/webapp/logging.properties.ftl" to="${escapeXmlAttribute(webOut)}/WEB-INF/logging.properties" />

    <mkdir at="${escapeXmlAttribute(webOut)}/js" />
    <mkdir at="${escapeXmlAttribute(webOut)}/css" />
</recipe>
