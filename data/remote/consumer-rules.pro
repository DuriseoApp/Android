# data:remote 소비자(app)에 적용되는 규칙.
# Retrofit 서비스 인터페이스(...Api)는 Retrofit 2.11 consumer 규칙이 유지하고, @Serializable DTO는
# kotlinx.serialization consumer 규칙이 serializer를 유지한다. 서버 문자열 → enum 매핑은 entries.name 비교라
# 이름 보존이 필요 없다 (Enum 이름은 생성자 문자열로 남는다). 그래서 별도 keep 규칙이 없다.
