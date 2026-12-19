# LiteRT-LM reads @Tool/@ToolParam via reflection
-keepattributes *Annotation*, Signature
-keep class com.fahad.offlineagent.agent.AgentTools { *; }
-keep class com.google.ai.edge.litertlm.** { *; }
# llama.cpp JNI bridge calls back into Kotlin by name
-keep class org.nehuatl.llamacpp.** { *; }
