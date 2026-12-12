package com.evolution.analysis.polyglot;

import java.net.URI;
import java.util.*;

/** Deliberately bounded URI candidate matching, not deployment/routing proof. */
public final class HttpUriPattern {
    public enum Match { MATCH, NO_MATCH, UNSUPPORTED }
    private HttpUriPattern() {}
    public static Match match(String request,String route) {
        return matchPath(requestPath(request),route,false,false);
    }
    /** Intersection of two literal single-segment URI templates, for candidate edges. */
    public static Match candidateMatch(String request,String route) {return matchPath(candidatePath(request),route,true,false);}
    /** Only for an evidenced Spring mapping; other frameworks keep their own glob semantics. */
    public static Match springCandidateMatch(String request,String route) {return matchPath(candidatePath(request),route,true,true);}
    private static Match matchPath(Optional<String> path,String route,boolean candidate,boolean spring) {
        if(path.isEmpty()||route==null||!route.startsWith("/")||unsafe(route))return Match.UNSUPPORTED;
        var actual=path.orElseThrow().split("/",-1);var expected=route.split("/",-1);
        // No target-supplied regular expressions or glob engine runs here.
        for(String part:expected)if((special(part)||spring&&part.indexOf('?')>=0)&&!isAllowedVariable(part,candidate)&&!(spring&&part.equals("*")))return Match.UNSUPPORTED;
        if(actual.length!=expected.length)return Match.NO_MATCH;
        for(int i=0;i<actual.length;i++) {
            if(spring&&expected[i].equals("*")){if(actual[i].isEmpty())return Match.UNSUPPORTED;continue;}
            if(isAllowedVariable(expected[i],candidate)||isAllowedVariable(actual[i],candidate)){if(actual[i].isEmpty()||expected[i].isEmpty())return Match.NO_MATCH;}
            else if(!actual[i].equals(expected[i]))return Match.NO_MATCH;
        }
        return Match.MATCH;
    }
    public static Optional<String> requestPath(String request) {
        return path(request,false);
    }
    public static Optional<String> candidatePath(String request) {return path(request,true);}
    private static Optional<String> path(String request,boolean templates) {
        if(request==null||unsafe(request))return Optional.empty();
        try {
            // Escape only template delimiters for URI parsing. Already percent-encoded
            // braces are never decoded into syntax, nor may templates name a host.
            if(templates&&(request.toLowerCase(Locale.ROOT).contains("%7b")||request.toLowerCase(Locale.ROOT).contains("%7d")
                    ||request.toLowerCase(Locale.ROOT).contains("%5b")||request.toLowerCase(Locale.ROOT).contains("%5d")))return Optional.empty();
            var uri=URI.create(templates?request.replace("{","%7B").replace("}","%7D").replace("[","%5B").replace("]","%5D"):request);
            if(uri.isAbsolute()&&(!Set.of("http","https","lb").contains(uri.getScheme())||uri.getHost()==null||uri.getRawUserInfo()!=null))return Optional.empty();
            if(!uri.isAbsolute()&&uri.getRawAuthority()!=null)return Optional.empty();
            String path=uri.getRawPath();
            if(path!=null&&templates)path=path.replace("%7B","{").replace("%7D","}").replace("%5B","[").replace("%5D","]");
            if(path==null||!path.startsWith("/")||unsafe(path)||Arrays.stream(path.split("/",-1)).anyMatch(p->special(p)&&(!templates||!variable(p))))return Optional.empty();
            return Optional.of(path);
        }catch(IllegalArgumentException invalid){return Optional.empty();}
    }
    /** Extracts the lowercase host component from an absolute HTTP/HTTPS/LB candidate URI,
     * omitting loopback aliases. Returns empty when relative or hostless. */
    public static Optional<String> host(String request) {
        if (request == null || unsafe(request)) return Optional.empty();
        try {
            var uri = URI.create(request.replace("{", "%7B").replace("}", "%7D"));
            if (!uri.isAbsolute() || !Set.of("http", "https", "lb").contains(uri.getScheme())) return Optional.empty();
            String host = uri.getHost();
            if (host == null || host.isBlank()) return Optional.empty();
            String lower = host.toLowerCase(Locale.ROOT);
            if (Set.of("localhost", "127.0.0.1", "0.0.0.0").contains(lower)) return Optional.empty();
            return Optional.of(lower);
        } catch (IllegalArgumentException invalid) {
            return Optional.empty();
        }
    }
    private static boolean unsafe(String value) {
        String lower=value.toLowerCase(Locale.ROOT);
        return value.indexOf('\\')>=0||value.indexOf(';')>=0||lower.contains("%2f")||lower.contains("%5c")||lower.contains("%2e")
                ||Arrays.stream(value.split("/",-1)).anyMatch(p->p.equals(".")||p.equals(".."));
    }
    private static boolean isAllowedVariable(String part,boolean allowRegex){return variable(part)||(allowRegex&&regexVariable(part));}
    private static boolean variable(String part){return part.matches("\\{[A-Za-z_][A-Za-z0-9_]*}")||part.matches(":[A-Za-z_][A-Za-z0-9_]*");}
    private static boolean regexVariable(String part){
        if(part==null||part.length()<5||!part.startsWith("{")||!part.endsWith("}"))return false;
        int colon=part.indexOf(':',1);
        if(colon<=1||colon>=part.length()-2)return false;
        String name=part.substring(1,colon);
        if(!name.matches("[A-Za-z_][A-Za-z0-9_]*"))return false;
        int depth=0;
        for(int i=0;i<part.length();i++){
            char c=part.charAt(i);
            if(c=='{')depth++;
            else if(c=='}'){
                depth--;
                if(depth<0||(depth==0&&i<part.length()-1))return false;
            }
        }
        return depth==0;
    }
    private static boolean special(String part){return part.indexOf('{')>=0||part.indexOf('}')>=0||part.indexOf('*')>=0||part.startsWith(":");}
}
