using Xunit;

// MVP 프로필 테스트는 프로세스 전역 카탈로그(ItemCatalog·SkillCatalog·ClassCatalog·SeedWorld)를
// 잠시 seed-mvp 로 갈아 끼우고 끝나면 되돌린다. 전역 상태를 쓰는 테스트가 병렬로 돌면
// 서로의 카탈로그를 밟으므로 이 어셈블리는 직렬로 돌린다(테스트 총 시간은 몇 초 수준).
[assembly: CollectionBehavior(DisableTestParallelization = true)]
