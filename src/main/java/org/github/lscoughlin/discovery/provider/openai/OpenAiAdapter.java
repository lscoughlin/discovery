package org.github.lscoughlin.discovery.provider.openai;
import java.net.URI;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.github.lscoughlin.discovery.*;
import org.github.lscoughlin.discovery.provider.http.JsonHttpSender;
import tools.jackson.databind.*;

public final class OpenAiAdapter implements QueryExpander, Reranker {
 private static final ObjectMapper JSON = new ObjectMapper();
 private final URI endpoint; private final String key, model, effort; private final JsonHttpSender sender;
 public OpenAiAdapter(URI endpoint, String key, String model, String effort, JsonHttpSender sender) { this.endpoint=endpoint; this.key=key; this.model=model; this.effort=effort; this.sender=sender; }
 public CompletableFuture<List<String>> expand(String question, Duration remaining) { return call(question, null, 0, remaining).thenApply(n -> { var out=new ArrayList<String>(); for(var v: array(n,"queries")) { if(!v.isString()) throw new IllegalArgumentException("Invalid provider output"); out.add(v.asString()); } return out; }); }
 public CompletableFuture<List<Integer>> rerank(String question,List<String> excerpts,int limit,Duration remaining) { return call(question,excerpts,limit,remaining).thenApply(n -> { var out=new ArrayList<Integer>(); for(var v: array(n,"indices")) { if(!v.isIntegralNumber() || !v.canConvertToInt()) throw new IllegalArgumentException("Invalid provider output"); out.add(v.asInt()); } return out; }); }
 private static JsonNode array(JsonNode n,String key) { var a=n.get(key); if(!n.isObject() || n.size()!=1 || a==null || !a.isArray()) throw new IllegalArgumentException("Invalid provider output"); return a; }
 private CompletableFuture<JsonNode> call(String question,List<String> excerpts,int limit,Duration remaining) {
  boolean expand=excerpts==null; String field=expand?"queries":"indices";
  var schema=Map.of("type","object","properties",Map.of(field,Map.of("type","array","items",Map.of("type",expand?"string":"integer"))),"required",List.of(field),"additionalProperties",false);
  String instruction=expand?"Generate up to three distinct focused search queries. Return queries in JSON.":"Rank the indexed excerpts by relevance to the question. Return the requested number of indices in rank order.";
  Object user=expand?question:Map.of("question",question,"excerpts",indexed(excerpts),"limit",limit);
  Map<String,Object> body=new LinkedHashMap<>(); body.put("model",model);
  body.put("instructions",instruction); body.put("input",expand?question:JSON.writeValueAsString(user)); body.put("text",Map.of("format",Map.of("type","json_schema","name",field,"strict",true,"schema",schema))); if(expand && effort!=null) body.put("reasoning",Map.of("effort",effort));
  try { var builder=HttpRequest.newBuilder(endpoint).timeout(remaining).header("Content-Type","application/json"); builder.header("Authorization","Bearer "+key);
   var request=builder.POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build();
   var upstream=sender.send(request); var result=upstream.thenApply(OpenAiAdapter::parse); result.whenComplete((v,e)->{if(result.isCancelled()) upstream.cancel(true);}); return result;
  } catch(Exception e) { return CompletableFuture.failedFuture(new IllegalArgumentException("Provider request failed")); }
 }
 private static List<Map<String,Object>> indexed(List<String> excerpts) { var out=new ArrayList<Map<String,Object>>(); for(int i=0;i<excerpts.size();i++) out.add(Map.of("index",i,"text",excerpts.get(i))); return out; }
 private static JsonNode parse(JsonNode root) { try { if(!"completed".equals(root.path("status").asString())) throw new IllegalArgumentException(); StringBuilder text=new StringBuilder(); for(var item:root.path("output")) if("message".equals(item.path("type").asString())) for(var block:item.path("content")) { String type=block.path("type").asString(); if("refusal".equals(type)) throw new IllegalArgumentException(); if("output_text".equals(type)) text.append(block.path("text").asString()); } return JSON.readTree(text.toString()); } catch(Exception e) { throw new IllegalArgumentException("Invalid provider response"); } }
}
