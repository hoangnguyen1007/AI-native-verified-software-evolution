package com.evolution.analysis.spring.universal;

import com.evolution.analysis.contract.common.*;
import com.evolution.analysis.contract.identity.EntityIdentity;
import com.evolution.analysis.contract.semantic.*;
import com.evolution.analysis.evidence.CapabilityGapRecord;
import com.evolution.analysis.frontend.TypeDeclarationRecord;
import com.evolution.analysis.graph.GraphJson;
import com.evolution.analysis.ingestion.IngestionEvidence;
import com.evolution.analysis.spring.condition.*;
import java.util.*;
import java.util.regex.Pattern;

/** Declaration-level HTTP entry points. Handler activation and potential call paths remain separate evidence. */
public final class WebRouteMapper {
    private static final String PREFIX="org.springframework.web.bind.annotation.";
    private static final String MEDIA_TYPE_PREFIX="org.springframework.http.MediaType.";
    private static final Set<String> CONTROLLER_ANNOTATIONS=Set.of(
            PREFIX+"RestController",
            "org.springframework.stereotype.Controller",
            "org.springframework.data.rest.webmvc.RepositoryRestController",
            "org.springframework.data.rest.webmvc.BasePathAwareController");
    private static final Set<String> FEIGN_ANNOTATIONS=Set.of(
            "org.springframework.cloud.openfeign.FeignClient",
            "org.springframework.cloud.netflix.feign.FeignClient");
    private static final String REPO_REST_RESOURCE="org.springframework.data.rest.core.annotation.RepositoryRestResource";
    private static final String REST_RESOURCE="org.springframework.data.rest.core.annotation.RestResource";
    private static final Set<String> SPRING_DATA_QUERY_ANNOTATIONS = Set.of(
            "org.springframework.data.jpa.repository.Query",
            "org.springframework.data.mongodb.repository.Query",
            "org.springframework.data.r2dbc.repository.Query",
            "org.springframework.data.jdbc.repository.query.Query",
            "org.springframework.data.neo4j.repository.query.Query",
            "org.springframework.data.elasticsearch.annotations.Query");
    private static final Pattern DERIVED_REPOSITORY_QUERY =
            Pattern.compile("(?:find|read|get|query|search|stream|count|exists)[a-zA-Z0-9_]*By[A-Z][a-zA-Z0-9_]*");
    private static final Pattern RESOURCE_SEGMENT = Pattern.compile("[a-zA-Z0-9_-]+");
    private static final Map<String,String> SHORTCUTS=Map.of("GetMapping","GET","PostMapping","POST","PutMapping","PUT","DeleteMapping","DELETE","PatchMapping","PATCH");
    private static final Set<String> METHODS=Set.of("GET","HEAD","POST","PUT","PATCH","DELETE","OPTIONS","TRACE");
    private static final Map<String,String> MEDIA_TYPE_VALUES=Map.ofEntries(
            Map.entry("ALL_VALUE","*/*"),
            Map.entry("APPLICATION_ATOM_XML_VALUE","application/atom+xml"),
            Map.entry("APPLICATION_CBOR_VALUE","application/cbor"),
            Map.entry("APPLICATION_FORM_URLENCODED_VALUE","application/x-www-form-urlencoded"),
            Map.entry("APPLICATION_GRAPHQL_RESPONSE_VALUE","application/graphql-response+json"),
            Map.entry("APPLICATION_JSON_VALUE","application/json"),
            Map.entry("APPLICATION_JSON_UTF8_VALUE","application/json;charset=UTF-8"),
            Map.entry("APPLICATION_NDJSON_VALUE","application/x-ndjson"),
            Map.entry("APPLICATION_OCTET_STREAM_VALUE","application/octet-stream"),
            Map.entry("APPLICATION_PDF_VALUE","application/pdf"),
            Map.entry("APPLICATION_PROBLEM_JSON_VALUE","application/problem+json"),
            Map.entry("APPLICATION_PROBLEM_XML_VALUE","application/problem+xml"),
            Map.entry("APPLICATION_RSS_XML_VALUE","application/rss+xml"),
            Map.entry("APPLICATION_STREAM_JSON_VALUE","application/stream+json"),
            Map.entry("APPLICATION_XHTML_XML_VALUE","application/xhtml+xml"),
            Map.entry("APPLICATION_XML_VALUE","application/xml"),
            Map.entry("IMAGE_GIF_VALUE","image/gif"),
            Map.entry("IMAGE_JPEG_VALUE","image/jpeg"),
            Map.entry("IMAGE_PNG_VALUE","image/png"),
            Map.entry("MULTIPART_FORM_DATA_VALUE","multipart/form-data"),
            Map.entry("MULTIPART_MIXED_VALUE","multipart/mixed"),
            Map.entry("MULTIPART_RELATED_VALUE","multipart/related"),
            Map.entry("TEXT_EVENT_STREAM_VALUE","text/event-stream"),
            Map.entry("TEXT_HTML_VALUE","text/html"),
            Map.entry("TEXT_MARKDOWN_VALUE","text/markdown"),
            Map.entry("TEXT_PLAIN_VALUE","text/plain"),
            Map.entry("TEXT_XML_VALUE","text/xml"));
    public enum Status { MAPPED, NOT_CONTROLLER, UNKNOWN, LIMITED }
    public static final String KIND_CONTROLLER = "CONTROLLER";
    public static final String KIND_SPRING_DATA_REST_COLLECTION = "SPRING_DATA_REST_COLLECTION";
    public static final String KIND_SPRING_DATA_REST_ITEM = "SPRING_DATA_REST_ITEM";
    public static final String KIND_SPRING_DATA_REST_QUERY = "SPRING_DATA_REST_QUERY";
    public record Route(EntityIdentity controller,EntityIdentity handler,String path,List<String> methods,
                        List<String> params,List<String> headers,List<String> consumes,List<String> produces,
                        boolean implicitHead,ConditionEvidence evidence,String generatedKind) {
        public Route {
            methods=sorted(methods);params=sorted(params);headers=sorted(headers);consumes=sorted(consumes);produces=sorted(produces);
            generatedKind=(generatedKind==null||generatedKind.isBlank())?KIND_CONTROLLER:generatedKind;
        }
        public Route(EntityIdentity controller,EntityIdentity handler,String path,List<String> methods,
                     List<String> params,List<String> headers,List<String> consumes,List<String> produces,
                     boolean implicitHead,ConditionEvidence evidence) {
            this(controller,handler,path,methods,params,headers,consumes,produces,implicitHead,evidence,KIND_CONTROLLER);
        }
        public ContentDigest identity(){return IngestionEvidence.digest(this);}
    }
    public record Row(EntityIdentity handler,Status status,List<ContentDigest> routes,List<ConditionEvidence> evidence) {
        public Row {routes=List.copyOf(routes);evidence=List.copyOf(evidence);}
    }
    public record Result(ContentDigest inputIdentity,List<Route> routes,List<Row> rows,List<UniversalSpringEvidence.Issue> issues,List<CapabilityGapRecord> gaps) {
        public Result {routes=List.copyOf(routes);rows=List.copyOf(rows);issues=List.copyOf(issues);gaps=List.copyOf(gaps);}
        public ContentDigest identity(){return IngestionEvidence.digest(this);}
    }
    private record Mapping(List<String> paths,List<String> methods,List<String> params,List<String> headers,List<String> consumes,List<String> produces,ConditionEvidence evidence) {}
    public static Result map(SpringSourceEvidence source,Map<String,String> properties,int maxRoutes) {
        if(maxRoutes<1)throw new IllegalArgumentException("Positive route limit required");
        var input=IngestionEvidence.digest(List.of("spring.web-routes:m4u.2-v3",source.identity(),new TreeMap<>(properties),maxRoutes));
        String contextPrefix=resolveContextPrefix(properties);
        var routes=new ArrayList<Route>();var rows=new ArrayList<Row>();var issues=new ArrayList<UniversalSpringEvidence.Issue>();
        var typeDeclById=new HashMap<EntityIdentity,com.evolution.analysis.frontend.TypeDeclarationRecord>();
        for(var t:source.frontend().typeDeclarations())typeDeclById.put(t.type(),t);
        var concreteControllers=new LinkedHashSet<EntityIdentity>();
        for(var declaration:source.declarations().values())if(declaration.entity().origin()==EntityOrigin.PROJECT&&declaration.entity().kind()==EntityKind.TYPE){
            EntityIdentity typeId=declaration.entity().identity();
            if(isConcreteController(source,typeId,typeDeclById))concreteControllers.add(typeId);
        }
        var controllerMethodSignatures=new HashMap<EntityIdentity,Set<String>>();
        for(var declaration:source.declarations().values())if(declaration.entity().origin()==EntityOrigin.PROJECT&&declaration.entity().kind()==EntityKind.METHOD){
            var owner=source.owner(declaration.entity().identity());
            if(owner.isPresent()&&concreteControllers.contains(owner.orElseThrow())){
                var methodId=declaration.entity().identity();
                boolean hasMapping=webAnnotations(source, methodId).anyMatch(WebRouteMapper::mapping);
                if(hasMapping){
                    controllerMethodSignatures.computeIfAbsent(owner.orElseThrow(),k->new HashSet<>())
                            .add(methodSignatureKey(declaration.entity().canonicalName()));
                }
            }
        }
        for(var declaration:source.declarations().values())if(declaration.entity().origin()==EntityOrigin.PROJECT&&declaration.entity().kind()==EntityKind.METHOD) {
            var method=declaration.entity().identity();var uses=webAnnotations(source, method).toList();var mappings=uses.stream().filter(WebRouteMapper::mapping).toList();
            boolean unknown=uses.stream().anyMatch(a->a.name().isEmpty()&&a.use().spelling().matches("(?s).*\\w*Mapping.*"));
            if(mappings.isEmpty()&&!unknown)continue;
            var owner=source.owner(method);var evidence=source.evidence(method);var ids=new ArrayList<ContentDigest>();Status status;
            if(owner.isEmpty()||unknown||mappings.size()!=1) {status=Status.UNKNOWN;issue(issues,UniversalSpringEvidence.Reason.ROUTE_UNSUPPORTED,method,evidence);}
            else {
                EntityIdentity controller=owner.orElseThrow();
                boolean controllerKnown=concreteControllers.contains(controller);
                if(!controllerKnown){
                    List<EntityIdentity> inheritingControllers=concreteControllers.stream()
                            .filter(sub->!sub.equals(controller)&&source.ancestry(sub,Math.max(16,maxRoutes)).contains(controller))
                            .filter(sub->!controllerMethodSignatures.getOrDefault(sub,Set.of()).contains(methodSignatureKey(declaration.entity().canonicalName())))
                            .toList();
                    if(inheritingControllers.isEmpty()){
                        boolean anySub=source.frontend().typeDeclarations().stream().anyMatch(t->!t.type().equals(controller)
                                &&source.ancestry(t.type(),maxRoutes).contains(controller)&&hasControllerAnnotation(source,t.type()));
                        status=anySub?Status.UNKNOWN:Status.NOT_CONTROLLER;
                        if(anySub)issue(issues,UniversalSpringEvidence.Reason.ROUTE_UNSUPPORTED,method,evidence);
                    } else {
                        status=Status.MAPPED;
                        for(EntityIdentity targetCtrl:inheritingControllers){
                            status=mapMethodOntoController(source,targetCtrl,controller,method,mappings.getFirst(),evidence,properties,contextPrefix,maxRoutes,routes,ids,issues,input);
                            if(status!=Status.MAPPED)break;
                        }
                    }
                }
                else {
                    status=mapMethodOntoController(source,controller,controller,method,mappings.getFirst(),evidence,properties,contextPrefix,maxRoutes,routes,ids,issues,input);
                }
            }
            rows.add(new Row(method,status,ids,List.of(evidence)));
        }
        // Spring Data REST (@RepositoryRestResource) endpoints
        for(var declaration:source.declarations().values())if(declaration.entity().origin()==EntityOrigin.PROJECT&&declaration.entity().kind()==EntityKind.TYPE){
            EntityIdentity repoType=declaration.entity().identity();
            var restAnns=webAnnotations(source, repoType)
                    .filter(a->a.name().filter(REPO_REST_RESOURCE::equals).isPresent())
                    .toList();
            if(restAnns.isEmpty())continue;
            var ann=restAnns.getFirst();
            try{
                var attrs=LiteralConditionAnnotation.parse(ann.use().spelling());
                if(attrs.get("exported") instanceof LiteralConditionAnnotation.Bool b&&!b.value())continue;
                String basePath=properties.getOrDefault("spring.data.rest.base-path","");
                String seg=firstNonEmpty(
                        LiteralConditionAnnotation.strings(attrs,"path",List.of()),
                        LiteralConditionAnnotation.strings(attrs,"collectionResourceRel",List.of()));
                if(seg.isEmpty())seg=defaultRestResourcePath(declaration.entity().canonicalName());
                String collectionPath=applyContextPrefix(contextPrefix,combine(basePath,seg));
                String itemPath=combine(collectionPath,"{id}");
                if(2>maxRoutes-routes.size()){
                    issue(issues,UniversalSpringEvidence.Reason.RESOURCE_LIMIT,repoType,ann.evidence());
                    continue;
                }
                var colProof=new ConditionEvidence.Derived(List.of(input,ann.evidence().identity()),UniversalSpringEvidence.PROVIDER,"http-route:"+repoType.value()+":"+collectionPath);
                var itemProof=new ConditionEvidence.Derived(List.of(input,ann.evidence().identity()),UniversalSpringEvidence.PROVIDER,"http-route:"+repoType.value()+":"+itemPath);
                routes.add(new Route(repoType,repoType,collectionPath,List.of("GET","POST"),List.of(),List.of(),List.of(),List.of(),true,colProof,KIND_SPRING_DATA_REST_COLLECTION));
                routes.add(new Route(repoType,repoType,itemPath,List.of("GET","PUT","PATCH","DELETE"),List.of(),List.of(),List.of(),List.of(),true,itemProof,KIND_SPRING_DATA_REST_ITEM));
                var typeDeclaration = typeDeclById.get(repoType);
                if (typeDeclaration != null && typeDeclaration.kind() == TypeDeclarationRecord.Kind.INTERFACE) {
                    mapRepositoryQueries(source, repoType, collectionPath, ann.evidence(), input,
                            maxRoutes, routes, rows, issues);
                }
            }catch(IllegalArgumentException invalid){
                issue(issues,UniversalSpringEvidence.Reason.ROUTE_UNSUPPORTED,repoType,ann.evidence());
            }
        }
        var routeKeys=new HashMap<ContentDigest,Route>();
        for(var route:routes) {
            var key=IngestionEvidence.digest(List.of(route.path(),route.methods(),route.params(),route.headers(),route.consumes(),route.produces()));
            var previous=routeKeys.putIfAbsent(key,route);
            if(previous!=null&&!previous.handler().equals(route.handler()))issues.add(new UniversalSpringEvidence.Issue(UniversalSpringEvidence.Reason.ROUTE_AMBIGUOUS,key.value(),List.of(previous.evidence(),route.evidence())));
        }
        return new Result(input,routes.stream().distinct().sorted(Comparator.comparing(Route::identity)).toList(),rows,issues,
                UniversalSpringEvidence.gaps(source.manifest().snapshot().identity(),input,issues));
    }

    private static void mapRepositoryQueries(SpringSourceEvidence source, EntityIdentity repository,
            String collectionPath, ConditionEvidence repositoryEvidence, ContentDigest input,
            int maxRoutes, List<Route> routes, List<Row> rows, List<UniversalSpringEvidence.Issue> issues) {
        for (var member : new TreeSet<>(source.declaredMembers(repository))) {
            var declaration = source.declarations().get(member);
            if (declaration == null || declaration.entity().origin() != EntityOrigin.PROJECT
                    || declaration.entity().kind() != EntityKind.METHOD
                    || !declaration.spelling().stripTrailing().endsWith(";")) {
                continue;
            }
            String canonical = declaration.entity().canonicalName();
            if (!canonical.startsWith("java:v1:[\"method\",")) {
                continue;
            }
            var tuple = GraphJson.array(GraphJson.read(canonical.substring("java:v1:".length()),
                    GraphJson.Limits.defaults()));
            String methodName = GraphJson.string(tuple.get(2));
            var memberAnns = webAnnotations(source, member).toList();
            boolean hasQueryAnnotation = memberAnns.stream()
                    .anyMatch(a -> a.name().filter(SPRING_DATA_QUERY_ANNOTATIONS::contains).isPresent());
            var annotations = memberAnns.stream()
                    .filter(a -> a.name().filter(REST_RESOURCE::equals).isPresent()).toList();
            // A CRUD override is still the item resource unless annotated with @Query or explicit @RestResource.
            boolean derivedQuery = DERIVED_REPOSITORY_QUERY.matcher(methodName).matches()
                    && !Set.of("findById", "existsById").contains(methodName);
            if (!derivedQuery && !hasQueryAnnotation) {
                continue;
            }
            var methodEvidence = source.evidence(member);
            try {
                if (annotations.size() > 1) {
                    throw new IllegalArgumentException("Multiple REST resource annotations");
                }
                String segment = methodName;
                var evidence = new ArrayList<>(List.of(input, repositoryEvidence.identity(), methodEvidence.identity()));
                if (!annotations.isEmpty()) {
                    var annotation = annotations.getFirst();
                    var attrs = LiteralConditionAnnotation.parse(annotation.use().spelling());
                    if (!LiteralConditionAnnotation.bool(attrs, "exported", true)) {
                        continue;
                    }
                    String override = LiteralConditionAnnotation.string(attrs, "path", "");
                    if (!override.isEmpty()) {
                        segment = override;
                    }
                    evidence.add(annotation.evidence().identity());
                }
                if (!RESOURCE_SEGMENT.matcher(segment).matches()) {
                    throw new IllegalArgumentException("Unsupported query resource path segment");
                }
                if (routes.size() == maxRoutes) {
                    issue(issues, UniversalSpringEvidence.Reason.RESOURCE_LIMIT, member, methodEvidence);
                    rows.add(new Row(member, Status.LIMITED, List.of(), List.of(methodEvidence)));
                    continue;
                }
                String path = combine(collectionPath, "search/" + segment);
                var proof = new ConditionEvidence.Derived(evidence, UniversalSpringEvidence.PROVIDER,
                        "http-route:" + repository.value() + ":" + member.value() + ":" + path);
                var route = new Route(repository, member, path, List.of("GET"), List.of(), List.of(),
                        List.of(), List.of(), true, proof, KIND_SPRING_DATA_REST_QUERY);
                routes.add(route);
                rows.add(new Row(member, Status.MAPPED, List.of(route.identity()), List.of(methodEvidence)));
            } catch (IllegalArgumentException invalid) {
                issue(issues, UniversalSpringEvidence.Reason.ROUTE_UNSUPPORTED, member, methodEvidence);
                rows.add(new Row(member, Status.UNKNOWN, List.of(), List.of(methodEvidence)));
            }
        }
    }
    private static java.util.stream.Stream<SpringSourceEvidence.Annotation> webAnnotations(
            SpringSourceEvidence source, EntityIdentity owner) {
        return source.annotations(owner).stream().map(source::webDeclarationAnnotation);
    }
    private static boolean mapping(SpringSourceEvidence.Annotation a){return a.name().filter(n->n.equals(PREFIX+"RequestMapping")||n.startsWith(PREFIX)&&SHORTCUTS.containsKey(n.substring(PREFIX.length()))).isPresent();}
    private static Mapping decode(SpringSourceEvidence.Annotation use,Map<String,String> properties) {
        var attrs=LiteralConditionAnnotation.parse(use.use().spelling());
        if(!Set.of("value","path","method","params","headers","consumes","produces","name").containsAll(attrs.keySet()))throw new IllegalArgumentException();
        var paths=LiteralConditionAnnotation.strings(attrs,"path",List.of());var alias=LiteralConditionAnnotation.strings(attrs,"value",List.of());
        if(!paths.isEmpty()&&!alias.isEmpty()&&!paths.equals(alias))throw new IllegalArgumentException();
        if(paths.isEmpty())paths=alias;if(paths.isEmpty())paths=List.of("");
        var methods=new ArrayList<String>();String shortcut=SHORTCUTS.get(use.name().orElseThrow().substring(PREFIX.length()));
        if(shortcut!=null){if(attrs.containsKey("method"))throw new IllegalArgumentException();methods.add(shortcut);}
        if(attrs.containsKey("method")) {
            var value=attrs.get("method");
            if(value instanceof LiteralConditionAnnotation.Enums enums)for(String name:enums.names()) {
                String method=name.substring(name.lastIndexOf('.')+1);if(!METHODS.contains(method))throw new IllegalArgumentException();methods.add(method);
            }else if(!(value instanceof LiteralConditionAnnotation.Strings strings&&strings.values().isEmpty()))throw new IllegalArgumentException();
        }
        return new Mapping(paths.stream().map(p->resolve(p,properties)).toList(),methods,
                LiteralConditionAnnotation.strings(attrs,"params",List.of()).stream().map(p->resolve(p,properties)).toList(),LiteralConditionAnnotation.strings(attrs,"headers",List.of()).stream().map(p->resolve(p,properties)).toList(),
                mediaTypes(attrs,"consumes",properties),mediaTypes(attrs,"produces",properties),use.evidence());
    }
    private static List<String> mediaTypes(Map<String,LiteralConditionAnnotation.Value> attrs,String name,Map<String,String> properties) {
        var value=attrs.get(name);
        if(value==null)return List.of();
        if(value instanceof LiteralConditionAnnotation.Strings strings)return strings.values().stream().map(p->resolve(p,properties)).toList();
        if(value instanceof LiteralConditionAnnotation.Enums enums) {
            var decoded=new ArrayList<String>(enums.names().size());
            for(String raw:enums.names()) {
                if(!raw.startsWith("MediaType.")&&!raw.startsWith(MEDIA_TYPE_PREFIX))throw new IllegalArgumentException();
                String constant=raw.substring(raw.lastIndexOf('.')+1);
                String mediaType=MEDIA_TYPE_VALUES.get(constant);
                if(mediaType==null)throw new IllegalArgumentException();
                decoded.add(mediaType);
            }
            return List.copyOf(decoded);
        }
        throw new IllegalArgumentException();
    }
    private static String resolve(String path,Map<String,String> properties) {
        for(int depth=0;path.contains("${")&&depth<32;depth++) {
            int start=path.indexOf("${"),end=path.indexOf('}',start);if(end<0)throw new IllegalArgumentException();
            String key=path.substring(start+2,end);int colon=key.indexOf(':');String value=properties.get(colon<0?key:key.substring(0,colon));
            if(value==null&&colon>=0)value=key.substring(colon+1);if(value==null)throw new IllegalArgumentException();path=path.substring(0,start)+value+path.substring(end+1);
            if(path.length()>16384)throw new IllegalArgumentException();
        }
        if(path.contains("${")||path.contains("#{")||path.indexOf('\0')>=0)throw new IllegalArgumentException();return path;
    }
    private static String combine(String parent,String child) {
        // Wildcard concatenation depends on the selected Ant/PathPattern strategy.
        if(hasUnbracedWildcard(parent))throw new IllegalArgumentException();
        if(parent.isEmpty()&&child.isEmpty())return "";
        if(parent.isEmpty())return child.startsWith("/")?child:"/"+child;
        if(child.isEmpty())return parent.startsWith("/")?parent:"/"+parent;
        String base=parent.startsWith("/")?parent:"/"+parent;
        return base+(base.endsWith("/")&&child.startsWith("/")?child.substring(1):!base.endsWith("/")&&!child.startsWith("/")?"/"+child:child);
    }
    private static boolean hasUnbracedWildcard(String path){
        int braceDepth=0;
        for(int i=0;i<path.length();i++){
            char c=path.charAt(i);
            if(c=='{')braceDepth++;
            else if(c=='}'){
                if(braceDepth==0)return true;
                braceDepth--;
            }else if((c=='*'||c=='?')&&braceDepth==0){
                return true;
            }
        }
        return braceDepth!=0;
    }
    private static List<String> sorted(Collection<String> values){return values.stream().distinct().sorted().toList();}
    private static List<String> union(List<String>a,List<String>b){var values=new TreeSet<>(a);values.addAll(b);return List.copyOf(values);}
    private static void issue(List<UniversalSpringEvidence.Issue> issues,UniversalSpringEvidence.Reason reason,EntityIdentity method,ConditionEvidence evidence){issues.add(new UniversalSpringEvidence.Issue(reason,method.value(),List.of(evidence)));}
    private static boolean hasControllerAnnotation(SpringSourceEvidence source,EntityIdentity typeId){
        return webAnnotations(source, typeId).anyMatch(a->a.name().filter(CONTROLLER_ANNOTATIONS::contains).isPresent());
    }
    private static boolean hasFeignAnnotation(SpringSourceEvidence source,EntityIdentity typeId){
        return webAnnotations(source, typeId).anyMatch(a->a.name().filter(FEIGN_ANNOTATIONS::contains).isPresent());
    }
    private static boolean isConcreteController(SpringSourceEvidence source,EntityIdentity typeId,Map<EntityIdentity,com.evolution.analysis.frontend.TypeDeclarationRecord> typeDeclById){
        if(!hasControllerAnnotation(source,typeId)||hasFeignAnnotation(source,typeId))return false;
        var td=typeDeclById.get(typeId);
        return td==null||(td.kind()!=com.evolution.analysis.frontend.TypeDeclarationRecord.Kind.INTERFACE&&!td.abstractType());
    }
    private static Status mapMethodOntoController(SpringSourceEvidence source,EntityIdentity controller,EntityIdentity declaringOwner,
            EntityIdentity method,SpringSourceEvidence.Annotation localAnn,ConditionEvidence methodEvidence,Map<String,String> properties,
            String contextPrefix,int maxRoutes,List<Route> routes,List<ContentDigest> ids,List<UniversalSpringEvidence.Issue> issues,ContentDigest input){
        try {
            var bases=webAnnotations(source, controller).filter(WebRouteMapper::mapping).toList();
            if(bases.isEmpty()&&!controller.equals(declaringOwner)){
                bases=webAnnotations(source, declaringOwner).filter(WebRouteMapper::mapping).toList();
            }
            if(bases.isEmpty()){
                for(EntityIdentity anc:source.ancestry(controller,Math.max(16,maxRoutes))){
                    if(anc.equals(controller)||anc.equals(declaringOwner))continue;
                    var ancBases=webAnnotations(source, anc).filter(WebRouteMapper::mapping).toList();
                    if(!ancBases.isEmpty()){bases=ancBases;break;}
                }
            }
            if(bases.size()>1)throw new IllegalArgumentException();
            Mapping base=bases.isEmpty()?new Mapping(List.of(""),List.of(),List.of(),List.of(),List.of(),List.of(),source.evidence(controller)):decode(bases.getFirst(),properties);
            Mapping local=decode(localAnn,properties);
            long count=(long)base.paths().size()*local.paths().size();
            if(count>maxRoutes-routes.size()) {issue(issues,UniversalSpringEvidence.Reason.RESOURCE_LIMIT,method,methodEvidence);return Status.LIMITED;}
            var methods=union(base.methods(),local.methods());var params=union(base.params(),local.params());var headers=union(base.headers(),local.headers());
            var consumes=local.consumes().isEmpty()?base.consumes():local.consumes();var produces=local.produces().isEmpty()?base.produces():local.produces();
            for(String parent:base.paths())for(String child:local.paths()) {
                String path=applyContextPrefix(contextPrefix,combine(parent,child));
                var proof=new ConditionEvidence.Derived(List.of(input,base.evidence().identity(),local.evidence().identity()),UniversalSpringEvidence.PROVIDER,"http-route:"+controller.value()+":"+method.value()+":"+path);
                var route=new Route(controller,method,path,methods,params,headers,consumes,produces,methods.contains("GET"),proof,KIND_CONTROLLER);
                routes.add(route);ids.add(route.identity());
            }
            return Status.MAPPED;
        }catch(IllegalArgumentException invalid){
            issue(issues,UniversalSpringEvidence.Reason.ROUTE_UNSUPPORTED,method,methodEvidence);
            return Status.UNKNOWN;
        }
    }
    private static String resolveContextPrefix(Map<String,String> properties) {
        if (properties == null || properties.isEmpty()) return "";
        String base = firstResolvedConfigPath(properties,
                "server.servlet.context-path", "server.servlet.contextPath",
                "server.context-path", "server.contextPath",
                "spring.webflux.base-path", "spring.webflux.basePath");
        String servletPath = firstResolvedConfigPath(properties,
                "spring.mvc.servlet.path", "spring.mvc.servletPath");
        return combine(base, servletPath);
    }
    private static String firstResolvedConfigPath(Map<String,String> properties, String... keys) {
        for (String key : keys) {
            String raw = properties.get(key);
            if (raw == null || raw.isBlank()) continue;
            try {
                String resolved = resolve(raw.trim(), properties).trim();
                if (resolved.isEmpty() || "/".equals(resolved)) continue;
                while (resolved.endsWith("/") && resolved.length() > 1) {
                    resolved = resolved.substring(0, resolved.length() - 1);
                }
                if (resolved.isEmpty() || "/".equals(resolved)) continue;
                return resolved.startsWith("/") ? resolved : "/" + resolved;
            } catch (IllegalArgumentException ignored) {
                // Unresolved placeholder must not invent a speculative route prefix (I2/I4).
            }
        }
        return "";
    }
    private static String applyContextPrefix(String contextPrefix, String path) {
        if (contextPrefix == null || contextPrefix.isEmpty()) return path;
        if (path == null || path.isEmpty() || "/".equals(path)) return contextPrefix;
        if (path.equals(contextPrefix) || path.startsWith(contextPrefix + "/")) return path;
        return combine(contextPrefix, path);
    }
    private static String methodSignatureKey(String canonical){
        if(canonical==null)return "";
        final String methodPrefix="java:v1:[\"method\",";
        if(canonical.startsWith(methodPrefix)){
            int depth=0;
            boolean inStr=false;
            for(int i=methodPrefix.length();i<canonical.length();i++){
                char c=canonical.charAt(i);
                if(inStr){if(c=='\\')i++;else if(c=='"')inStr=false;continue;}
                if(c=='"')inStr=true;
                else if(c=='[')depth++;
                else if(c==']'&&--depth==0)return canonical.substring(i+1);
            }
        }
        int hash=canonical.indexOf('#');
        return hash>=0?canonical.substring(hash+1):canonical;
    }
    private static String firstNonEmpty(List<String> primary,List<String> secondary){
        if(!primary.isEmpty()&&!primary.getFirst().isEmpty())return primary.getFirst();
        if(!secondary.isEmpty()&&!secondary.getFirst().isEmpty())return secondary.getFirst();
        return "";
    }
    private static String defaultRestResourcePath(String canonicalName){
        String simple=canonicalName==null?"":canonicalName;
        if(simple.startsWith("java:v1:[")){
            var tuple=GraphJson.array(GraphJson.read(simple.substring("java:v1:".length()),GraphJson.Limits.defaults()));
            if(tuple.size()>=3){
                String kind=GraphJson.string(tuple.get(0));
                if("type".equals(kind)||"member-type".equals(kind)){
                    simple=GraphJson.string(tuple.get(2));
                }else{
                    throw new IllegalArgumentException("Unsupported repository type canonical name");
                }
            }else{
                throw new IllegalArgumentException("Unsupported repository type canonical name");
            }
        }else{
            int dot=simple.lastIndexOf('.');
            if(dot>=0)simple=simple.substring(dot+1);
            int dollar=simple.lastIndexOf('$');
            if(dollar>=0)simple=simple.substring(dollar+1);
        }
        if(simple.endsWith("Repository")&&simple.length()>"Repository".length())simple=simple.substring(0,simple.length()-"Repository".length());
        if(simple.isEmpty()||!RESOURCE_SEGMENT.matcher(simple).matches()){
            throw new IllegalArgumentException("Unsupported default REST resource name");
        }
        return Character.toLowerCase(simple.charAt(0))+simple.substring(1)+"s";
    }
    private WebRouteMapper() {}
}
