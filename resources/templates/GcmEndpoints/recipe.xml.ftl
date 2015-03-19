<?xml version="1.0"?>
<recipe>
    <#if mergeClient>
        <merge from="client/client-build.gradle.ftl" to="${escapeXmlAttribute(clientDir)}/build.gradle" />
        <merge from="client/AndroidManifest.xml.ftl" to="${escapeXmlAttribute(manifestDir)}/AndroidManifest.xml" />
    </#if>

    <instantiate from="build.gradle.ftl" to="${escapeXmlAttribute(projectOut)}/build.gradle" />
    <merge from="settings.gradle.ftl" to="${escapeXmlAttribute(topOut)}/settings.gradle" />

    <instantiate from="src/main/MessagingEndpoint.java.ftl" to="${escapeXmlAttribute(srcOut)}/MessagingEndpoint.java" />
    <instantiate from="src/main/OfyService.java.ftl" to="${escapeXmlAttribute(srcOut)}/OfyService.java" />
    <instantiate from="src/main/RegistrationEndpoint.java.ftl" to="${escapeXmlAttribute(srcOut)}/RegistrationEndpoint.java" />
    <instantiate from="src/main/RegistrationRecord.java.ftl" to="${escapeXmlAttribute(srcOut)}/RegistrationRecord.java" />

    <instantiate from="src/webapp/appengine-web.xml.ftl" to="${escapeXmlAttribute(webOut)}/WEB-INF/appengine-web.xml" />
    <instantiate from="src/webapp/index.html.ftl" to="${escapeXmlAttribute(webOut)}/index.html" />
    <instantiate from="src/webapp/web.xml.ftl" to="${escapeXmlAttribute(webOut)}/WEB-INF/web.xml" />
    <instantiate from="src/webapp/logging.properties.ftl" to="${escapeXmlAttribute(webOut)}/WEB-INF/logging.properties" />

    <mkdir at="${escapeXmlAttribute(webOut)}/js" />
    <mkdir at="${escapeXmlAttribute(webOut)}/css" />

    <open file="${escapeXmlAttribute(webOut)}/WEB-INF/appengine-web.xml"/>
</recipe>
