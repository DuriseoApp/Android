# release(R8) 규칙. 라이브러리가 자체 consumer 규칙을 주는 것(Hilt, Room, OkHttp, Retrofit 2.11,
# kotlinx.serialization, Firebase, Play Services Ads, Coil 등)은 여기에 중복해서 쓰지 않는다.
# 모듈별 규칙은 각 모듈의 consumer-rules.pro (docs/ARCHITECTURE.md 6장).

# 크래시 스택(Crashlytics·Play Console)을 읽을 수 있게 줄 번호와 원본 파일 이름 정보를 남긴다
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Retrofit 공식 안내: suspend 함수와 Response<T> 같은 제네릭 시그니처, 어노테이션을 리플렉션으로 읽는다
-keepattributes Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations, AnnotationDefault
-keepattributes *Annotation*
# suspend 함수의 마지막 Continuation 파라미터 타입을 Retrofit이 읽는다 (R8 full mode에서 제거되지 않게)
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation

# Credential Manager(Google 로그인): Play Services 구현체를 이름으로 찾아 로드한다
-if class androidx.credentials.CredentialManager
-keep class androidx.credentials.playservices.** { *; }

# Kakao SDK v2 공식 안내: 서버 응답 모델을 Gson이 필드 이름으로 채운다
-keep class com.kakao.sdk.**.model.* { <fields>; }
-keep class * extends com.google.gson.TypeAdapter
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken
-keepclassmembers,allowobfuscation class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-dontwarn com.kakao.sdk.**

# Tink(토큰 암호화 키셋): protobuf-lite 메시지의 필드를 리플렉션으로 읽는다 (tink-android가 이미 주지만 누락 시 키셋을 못 읽어 로그인이 풀린다)
-keepclassmembers class * extends com.google.crypto.tink.shaded.protobuf.GeneratedMessageLite {
    <fields>;
}
