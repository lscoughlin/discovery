package org.github.lscoughlin.discovery.provider;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.github.lscoughlin.discovery.provider.anthropic.AnthropicAdapter;
import org.github.lscoughlin.discovery.provider.openai.OpenAiAdapter;
import tools.jackson.databind.ObjectMapper;

class DirectAdaptersTest {
 private static final ObjectMapper JSON=new ObjectMapper();
 @Test void anthropicMixedBlocksAndRefusal() {
  var response=JSON.readTree("{\"stop_reason\":\"end_turn\",\"content\":[{\"type\":\"thinking\"},{\"type\":\"text\",\"text\":\"{\\\"queries\\\":[\\\"q\\\"]}\"}]}");
  var adapter=new AnthropicAdapter(URI.create("http://localhost/messages"),"fixture","model","high",request->{assertEquals("fixture",request.headers().firstValue("x-api-key").orElseThrow()); return CompletableFuture.completedFuture(response);});
  assertEquals(List.of("q"),adapter.expand("question",Duration.ofSeconds(1)).join());
  var refusal=new AnthropicAdapter(URI.create("http://localhost/messages"),"fixture","model",null,request->CompletableFuture.completedFuture(JSON.readTree("{\"stop_reason\":\"refusal\",\"content\":[]}")));
  assertThrows(Exception.class,()->refusal.expand("question",Duration.ofSeconds(1)).join());
 }
 @Test void openAiReasoningBeforeMessageAndStrictIntegers() {
  var response=JSON.readTree("{\"status\":\"completed\",\"output\":[{\"type\":\"reasoning\"},{\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"{\\\"indices\\\":[1,0]}\"}]}]}");
  var adapter=new OpenAiAdapter(URI.create("http://localhost/responses"),"fixture","model",null,request->{assertEquals("Bearer fixture",request.headers().firstValue("Authorization").orElseThrow()); return CompletableFuture.completedFuture(response);});
  assertEquals(List.of(1,0),adapter.rerank("question",List.of("a","b"),2,Duration.ofSeconds(1)).join());
 }
}
