/* Original synthetic diagnostics; no upstream documents, external entities, or files. */
#include <assert.h>
#include <string.h>
#include <stdio.h>
#include <libxml/parser.h>
#include <libxml/tree.h>
int main(void) {
    const char good[]="<message id=\"42\"><body>local</body></message>";
    const char bad[]="<message><body></message>";
    xmlDocPtr doc=xmlReadMemory(good,(int)strlen(good),"synthetic.xml",NULL,XML_PARSE_NONET);
    assert(doc);
    xmlNodePtr root=xmlDocGetRootElement(doc);
    assert(root && xmlStrEqual(root->name,BAD_CAST "message"));
    xmlChar *id=xmlGetProp(root,BAD_CAST "id");
    assert(id && xmlStrEqual(id,BAD_CAST "42"));
    xmlFree(id);
    xmlNodePtr body=root->children;
    assert(body && xmlStrEqual(body->name,BAD_CAST "body"));
    xmlChar *value=xmlNodeGetContent(body);
    assert(value && xmlStrEqual(value,BAD_CAST "local"));
    xmlFree(value); xmlFreeDoc(doc);
    assert(xmlReadMemory(bad,(int)strlen(bad),"bad.xml",NULL,
                        XML_PARSE_NONET | XML_PARSE_NOERROR | XML_PARSE_NOWARNING)==NULL);
    xmlCleanupParser();
    printf("LibXML2 host smoke PASS (%s)\n",LIBXML_DOTTED_VERSION);
    return 0;
}
