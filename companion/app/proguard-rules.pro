# Release builds shrink with R8. The activity and the services are kept through the manifest.

# Protobuf lite reads message fields by reflection.
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
