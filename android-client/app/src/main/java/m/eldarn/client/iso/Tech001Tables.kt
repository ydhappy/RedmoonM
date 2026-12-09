package m.eldarn.client.iso

/**
 * ART-TECH-001 ①②③ 납품 자산의 런타임 표(생성 코드).
 *
 * `android-client/tools/build_tech001_assets.py` 가 만든다. 손으로 고치지 않는다.
 * 이 파일은 안드로이드 의존이 없어 JVM 단위 시험과 골든 씬 렌더러가 같은 표를 쓴다.
 */
object Tech001Tables {
    const val SCHEMA = 1

    // ---------------------------------------------------------- 캐릭터 ①
    const val CHAR_CANVAS_W = 128
    const val CHAR_CANVAS_H = 128
    const val CHAR_PIVOT_X = 64f
    const val CHAR_PIVOT_Y = 112f
    const val CHAR_FRAMES_PER_CLASS = 512
    const val CHAR_PAGE_SIZE = 2048
    const val CHAR_COLS = 16
    val CHAR_CLASSES = arrayOf("knight", "archer", "mage", "priest")
    val CHAR_PAGES = arrayOf(
        arrayOf("art/tech001/chars/knight_0.png", "art/tech001/chars/knight_1.png"),
        arrayOf("art/tech001/chars/archer_0.png", "art/tech001/chars/archer_1.png"),
        arrayOf("art/tech001/chars/mage_0.png", "art/tech001/chars/mage_1.png"),
        arrayOf("art/tech001/chars/priest_0.png", "art/tech001/chars/priest_1.png"),
    )
    val CHAR_SHADOWS = arrayOf("art/tech001/chars/shadow_knight.png", "art/tech001/chars/shadow_archer.png", "art/tech001/chars/shadow_mage.png", "art/tech001/chars/shadow_priest.png")
    const val CHAR_SHADOW_W = 128
    const val CHAR_SHADOW_H = 52
    const val CHAR_SHADOW_PIVOT_X = 64f
    const val CHAR_SHADOW_PIVOT_Y = 6f
    /** 직업별 가시 신체 높이(캔버스 px) 중앙값 — 표시 높이 12.5%(135px)의 기준. */
    val CHAR_BODY_H = floatArrayOf(79.1000f, 78.9500f, 82.5500f, 77.0500f)

    // ---------------------------------------------------------- 모션(캐릭터)
    val MOTION_KEYS = arrayOf("idle", "walk", "run", "attack", "cast", "hit", "death", "block", "dodge", "interact")
    val MOTION_FRAMES = intArrayOf(4, 8, 8, 8, 8, 4, 8, 4, 6, 6)
    val MOTION_FPS = floatArrayOf(6.0000f, 12.0000f, 16.0000f, 12.0000f, 12.0000f, 12.0000f, 10.0000f, 10.0000f, 15.0000f, 10.0000f)
    val MOTION_LOOP = booleanArrayOf(true, true, true, false, false, false, false, false, false, false)

    /** 방향 인덱스 순서(8방향). */
    val DIR_KEYS = arrayOf("down", "down_left", "left", "up_left", "up", "up_right", "right", "down_right")

    /** draw-order.json: 직업 × 모션 × 방향, 뒤→앞 레이어(cape0 body1 shield2 weapon3). */
    const val DRAW_ORDER_STRIDE = 80
    /** 포즈 원본 표는 idle/attack/cast 3개이고, 나머지 모션은 이 포즈를 물려받는다. */
    val DRAW_ORDER_POSE = arrayOf("idle", "idle", "idle", "attack", "cast", "attack", "attack", "idle", "idle", "idle")
    val DRAW_ORDER = arrayOf(
        "0312", "3012", "3012", "3102", "2130", "2103", "2103", "2013", "0312", "3012", "3012", "3102", "2130", "2103", "2103", "2013", "0312", "3012", "3012", "3102", "2130", "2103", "2103", "2013", "0312", "3012", "3102", "3102", "2130", "2103", "2013", "2013", "0123", "0132", "3012", "3210", "3210", "2310", "2103", "0123", "0312", "3012", "3102", "3102", "2130", "2103", "2013", "2013", "0312", "3012", "3102", "3102", "2130", "2103", "2013", "2013", "0312", "3012", "3012", "3102", "2130", "2103", "2103", "2013", "0312", "3012", "3012", "3102", "2130", "2103", "2103", "2013", "0312", "3012", "3012", "3102", "2130", "2103", "2103", "2013",
        "301", "013", "013", "103", "103", "310", "310", "301", "301", "013", "013", "103", "103", "310", "310", "301", "301", "013", "013", "103", "103", "310", "310", "301", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "301", "013", "013", "103", "103", "310", "310", "301", "301", "013", "013", "103", "103", "310", "310", "301", "301", "013", "013", "103", "103", "310", "310", "301",
        "013", "031", "301", "310", "310", "130", "103", "013", "013", "031", "301", "310", "310", "130", "103", "013", "013", "031", "301", "310", "310", "130", "103", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "031", "301", "310", "310", "130", "103", "013", "013", "031", "301", "310", "310", "130", "103", "013", "013", "031", "301", "310", "310", "130", "103", "013",
        "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013", "013", "013", "310", "310", "310", "310", "013", "013",
    )

    // ---------------------------------------------------------- 몬스터 ②
    val MON_KEYS = arrayOf("slime", "wolf", "skeleton", "orc", "golem")
    val MON_KO = arrayOf("풀슬라임", "들늑대", "해골 병사", "오크 투사", "돌 골렘")
    val MON_CANVAS_W = intArrayOf(128, 152, 152, 224, 256)
    val MON_CANVAS_H = intArrayOf(128, 128, 160, 208, 256)
    val MON_PIVOT_X = floatArrayOf(64.0000f, 76.0000f, 76.0000f, 112.0000f, 134.0000f)
    val MON_PIVOT_Y = floatArrayOf(96.0000f, 104.0000f, 127.0000f, 160.0000f, 208.0000f)
    /** 가시 신체 높이(캔버스 px) — 표시 배율표(4.5~18%)의 기준. */
    val MON_BODY_H = floatArrayOf(56.0000f, 74.0000f, 96.0000f, 122.0000f, 186.0000f)
    val MON_SHADOW_OFFSET = floatArrayOf(-12.5000f, -12.5000f, -14.4000f, -16.5000f, -16.5000f)
    val MON_POSES = arrayOf("idle", "move", "attack", "hit", "death")
    val MON_POSE_FRAMES = intArrayOf(4, 6, 6, 3, 6)
    val MON_POSE_FPS = floatArrayOf(6.0000f, 10.0000f, 12.0000f, 12.0000f, 8.0000f)

    // ---------------------------------------------------------- 타일 ③
    const val TILE_COUNT = 288
    val TILE_IDS = arrayOf(
        "tile.terrain.grass_00", "tile.terrain.grass_01", "tile.terrain.grass_02", "tile.terrain.grass_03",
        "tile.terrain.grass_04", "tile.terrain.grass_05", "tile.terrain.grass_06", "tile.terrain.grass_07",
        "tile.terrain.dirt_00", "tile.terrain.dirt_01", "tile.terrain.dirt_02", "tile.terrain.dirt_03",
        "tile.terrain.dirt_04", "tile.terrain.dirt_05", "tile.terrain.dirt_06", "tile.terrain.dirt_07",
        "tile.terrain.gravel_00", "tile.terrain.gravel_01", "tile.terrain.gravel_02", "tile.terrain.gravel_03",
        "tile.terrain.gravel_04", "tile.terrain.gravel_05", "tile.terrain.gravel_06", "tile.terrain.gravel_07",
        "tile.terrain.flagstone_00", "tile.terrain.flagstone_01", "tile.terrain.flagstone_02", "tile.terrain.flagstone_03",
        "tile.terrain.flagstone_04", "tile.terrain.flagstone_05", "tile.terrain.flagstone_06", "tile.terrain.flagstone_07",
        "tile.terrain.sand_00", "tile.terrain.sand_01", "tile.terrain.sand_02", "tile.terrain.sand_03",
        "tile.terrain.sand_04", "tile.terrain.forest_00", "tile.terrain.forest_01", "tile.terrain.forest_02",
        "tile.terrain.forest_03", "tile.terrain.forest_04", "tile.terrain.mud_00", "tile.terrain.mud_01",
        "tile.terrain.mud_02", "tile.terrain.mud_03", "tile.terrain.mud_04", "tile.terrain.mud_05",
        "tile.transition.grass_dirt_m00", "tile.transition.grass_dirt_m01", "tile.transition.grass_dirt_m02", "tile.transition.grass_dirt_m03",
        "tile.transition.grass_dirt_m04", "tile.transition.grass_dirt_m05", "tile.transition.grass_dirt_m06", "tile.transition.grass_dirt_m07",
        "tile.transition.grass_dirt_m08", "tile.transition.grass_dirt_m09", "tile.transition.grass_dirt_m10", "tile.transition.grass_dirt_m11",
        "tile.transition.grass_dirt_m12", "tile.transition.grass_dirt_m13", "tile.transition.grass_dirt_m14", "tile.transition.grass_dirt_m15",
        "tile.transition.grass_gravel_m00", "tile.transition.grass_gravel_m01", "tile.transition.grass_gravel_m02", "tile.transition.grass_gravel_m03",
        "tile.transition.grass_gravel_m04", "tile.transition.grass_gravel_m05", "tile.transition.grass_gravel_m06", "tile.transition.grass_gravel_m07",
        "tile.transition.grass_gravel_m08", "tile.transition.grass_gravel_m09", "tile.transition.grass_gravel_m10", "tile.transition.grass_gravel_m11",
        "tile.transition.grass_gravel_m12", "tile.transition.grass_gravel_m13", "tile.transition.grass_gravel_m14", "tile.transition.grass_gravel_m15",
        "tile.transition.gravel_flagstone_m00", "tile.transition.gravel_flagstone_m01", "tile.transition.gravel_flagstone_m02", "tile.transition.gravel_flagstone_m03",
        "tile.transition.gravel_flagstone_m04", "tile.transition.gravel_flagstone_m05", "tile.transition.gravel_flagstone_m06", "tile.transition.gravel_flagstone_m07",
        "tile.transition.gravel_flagstone_m08", "tile.transition.gravel_flagstone_m09", "tile.transition.gravel_flagstone_m10", "tile.transition.gravel_flagstone_m11",
        "tile.transition.gravel_flagstone_m12", "tile.transition.gravel_flagstone_m13", "tile.transition.gravel_flagstone_m14", "tile.transition.gravel_flagstone_m15",
        "tile.transition.flagstone_sand_m00", "tile.transition.flagstone_sand_m01", "tile.transition.flagstone_sand_m02", "tile.transition.flagstone_sand_m03",
        "tile.transition.flagstone_sand_m04", "tile.transition.flagstone_sand_m05", "tile.transition.flagstone_sand_m06", "tile.transition.flagstone_sand_m07",
        "tile.transition.flagstone_sand_m08", "tile.transition.flagstone_sand_m09", "tile.transition.flagstone_sand_m10", "tile.transition.flagstone_sand_m11",
        "tile.transition.flagstone_sand_m12", "tile.transition.flagstone_sand_m13", "tile.transition.flagstone_sand_m14", "tile.transition.flagstone_sand_m15",
        "tile.water.base_00", "tile.water.base_01", "tile.water.base_02", "tile.water.base_03",
        "tile.water.base_04", "tile.water.base_05", "tile.water.base_06", "tile.water.base_07",
        "tile.water.shore_m00", "tile.water.shore_m01", "tile.water.shore_m02", "tile.water.shore_m03",
        "tile.water.shore_m04", "tile.water.shore_m05", "tile.water.shore_m06", "tile.water.shore_m07",
        "tile.water.shore_m08", "tile.water.shore_m09", "tile.water.shore_m10", "tile.water.shore_m11",
        "tile.water.shore_m12", "tile.water.shore_m13", "tile.water.shore_m14", "tile.water.shore_m15",
        "tile.struct.cliff_edge_sw", "tile.struct.cliff_edge_se", "tile.struct.cliff_edge_sw_se", "tile.struct.cliff_top",
        "tile.struct.cliff_face_a", "tile.struct.cliff_face_b", "tile.struct.stairs_a", "tile.struct.stairs_b",
        "tile.struct.stairs_c", "tile.struct.stairs_d", "tile.struct.wall_a", "tile.struct.wall_b",
        "tile.struct.wall_corner", "tile.struct.wall_crenel_a", "tile.struct.wall_crenel_b", "tile.struct.wall_mossy",
        "tile.struct.wall_dark", "tile.struct.wall_low", "tile.struct.pillar_tall", "tile.struct.pillar_short",
        "tile.struct.pillar_broken", "tile.struct.post_wood", "tile.struct.arch_l", "tile.struct.arch_r",
        "tile.struct.bridge_deck", "tile.struct.bridge_rail_sw", "tile.struct.bridge_rail_se", "tile.struct.bridge_end",
        "tile.struct.channel_a", "tile.struct.channel_b", "tile.struct.channel_dark", "tile.struct.channel_end",
        "tile.building.wall_plaster_a", "tile.building.wall_plaster_b", "tile.building.wall_plaster_c", "tile.building.wall_plaster_d",
        "tile.building.wall_plaster_e", "tile.building.wall_plaster_window", "tile.building.wall_plaster_shutter", "tile.building.wall_plaster_door",
        "tile.building.wall_plaster_double_door", "tile.building.wall_plaster_arch_door", "tile.building.wall_stone_a", "tile.building.wall_stone_b",
        "tile.building.wall_stone_window", "tile.building.wall_stone_door", "tile.building.wall_plank_a", "tile.building.wall_plank_b",
        "tile.building.wall_rubble", "tile.building.corner_timber_l", "tile.building.corner_timber_r", "tile.building.corner_stone",
        "tile.building.roof_hip_a", "tile.building.roof_hip_b", "tile.building.roof_hip_c", "tile.building.roof_slate_a",
        "tile.building.roof_slate_b", "tile.building.roof_thatch", "tile.building.roof_ridge", "tile.building.roof_ridge_b",
        "tile.building.chimney", "tile.building.awning", "tile.building.awning_b", "tile.building.sign_board",
        "tile.building.lantern", "tile.building.wall_plaster_f", "tile.building.wall_stone_c", "tile.building.wall_rubble_b",
        "tile.building.corner_rubble", "tile.building.roof_hip_d", "tile.building.roof_ridge_c", "tile.building.lantern_b",
        "tile.building.sign_board_b", "tile.building.roof_flat_plank", "tile.building.roof_flat_tile", "tile.building.roof_flat_thatch",
        "tile.building.roof_flat_slate", "tile.dungeon.floor_00", "tile.dungeon.floor_01", "tile.dungeon.floor_02",
        "tile.dungeon.floor_03", "tile.dungeon.floor_04", "tile.dungeon.floor_05", "tile.dungeon.floor_06",
        "tile.dungeon.floor_07", "tile.dungeon.wall_00", "tile.dungeon.wall_01", "tile.dungeon.wall_02",
        "tile.dungeon.wall_03", "tile.dungeon.wall_04", "tile.dungeon.wall_05", "tile.dungeon.wall_06",
        "tile.dungeon.wall_07", "tile.dungeon.pillar_full", "tile.dungeon.pillar_broken", "tile.dungeon.pillar_base",
        "tile.dungeon.pillar_capital", "tile.dungeon.door_stone", "tile.dungeon.door_iron", "tile.dungeon.door_portcullis",
        "tile.dungeon.door_rune", "tile.dungeon.stairs_down", "tile.dungeon.stairs_up", "tile.dungeon.rubble",
        "tile.dungeon.rubble_b", "tile.dungeon.bones", "tile.dungeon.bones_b", "tile.dungeon.grate",
        "tile.dungeon.grate_b", "tile.decor.tree_oak_trunk", "tile.decor.tree_oak_canopy", "tile.decor.tree_pine_trunk",
        "tile.decor.tree_pine_canopy", "tile.decor.tree_birch_trunk", "tile.decor.tree_birch_canopy", "tile.decor.tree_wide_trunk",
        "tile.decor.tree_wide_canopy", "tile.decor.tree_dead_trunk", "tile.decor.tree_dead_canopy", "tile.decor.rock_00",
        "tile.decor.rock_01", "tile.decor.rock_02", "tile.decor.rock_03", "tile.decor.rock_04",
        "tile.decor.rock_05", "tile.decor.bush_a", "tile.decor.bush_b", "tile.decor.bush_berry",
        "tile.decor.bush_dry", "tile.decor.bush_small", "tile.decor.tuft_a", "tile.decor.tuft_b",
        "tile.decor.tuft_flower_white", "tile.decor.tuft_flower_yellow", "tile.decor.flower_white", "tile.decor.flower_blue",
        "tile.decor.flower_red", "tile.decor.barrel", "tile.decor.crate", "tile.decor.well",
        "tile.decor.fence_h", "tile.decor.fence_v", "tile.decor.cart", "tile.decor.lamp_post",
        "tile.decor.barrel_b", "tile.decor.crate_b", "tile.decor.rock_big", "tile.decor.bush_c",
        "tile.decor.tuft_c", "tile.decor.tuft_d", "tile.decor.flower_blue_b", "tile.decor.brazier_stand",
    )
    val TILE_FILES = arrayOf(
        "art/tech001/tiles/tile_terrain_grass_00.png", "art/tech001/tiles/tile_terrain_grass_01.png", "art/tech001/tiles/tile_terrain_grass_02.png",
        "art/tech001/tiles/tile_terrain_grass_03.png", "art/tech001/tiles/tile_terrain_grass_04.png", "art/tech001/tiles/tile_terrain_grass_05.png",
        "art/tech001/tiles/tile_terrain_grass_06.png", "art/tech001/tiles/tile_terrain_grass_07.png", "art/tech001/tiles/tile_terrain_dirt_00.png",
        "art/tech001/tiles/tile_terrain_dirt_01.png", "art/tech001/tiles/tile_terrain_dirt_02.png", "art/tech001/tiles/tile_terrain_dirt_03.png",
        "art/tech001/tiles/tile_terrain_dirt_04.png", "art/tech001/tiles/tile_terrain_dirt_05.png", "art/tech001/tiles/tile_terrain_dirt_06.png",
        "art/tech001/tiles/tile_terrain_dirt_07.png", "art/tech001/tiles/tile_terrain_gravel_00.png", "art/tech001/tiles/tile_terrain_gravel_01.png",
        "art/tech001/tiles/tile_terrain_gravel_02.png", "art/tech001/tiles/tile_terrain_gravel_03.png", "art/tech001/tiles/tile_terrain_gravel_04.png",
        "art/tech001/tiles/tile_terrain_gravel_05.png", "art/tech001/tiles/tile_terrain_gravel_06.png", "art/tech001/tiles/tile_terrain_gravel_07.png",
        "art/tech001/tiles/tile_terrain_flagstone_00.png", "art/tech001/tiles/tile_terrain_flagstone_01.png", "art/tech001/tiles/tile_terrain_flagstone_02.png",
        "art/tech001/tiles/tile_terrain_flagstone_03.png", "art/tech001/tiles/tile_terrain_flagstone_04.png", "art/tech001/tiles/tile_terrain_flagstone_05.png",
        "art/tech001/tiles/tile_terrain_flagstone_06.png", "art/tech001/tiles/tile_terrain_flagstone_07.png", "art/tech001/tiles/tile_terrain_sand_00.png",
        "art/tech001/tiles/tile_terrain_sand_01.png", "art/tech001/tiles/tile_terrain_sand_02.png", "art/tech001/tiles/tile_terrain_sand_03.png",
        "art/tech001/tiles/tile_terrain_sand_04.png", "art/tech001/tiles/tile_terrain_forest_00.png", "art/tech001/tiles/tile_terrain_forest_01.png",
        "art/tech001/tiles/tile_terrain_forest_02.png", "art/tech001/tiles/tile_terrain_forest_03.png", "art/tech001/tiles/tile_terrain_forest_04.png",
        "art/tech001/tiles/tile_terrain_mud_00.png", "art/tech001/tiles/tile_terrain_mud_01.png", "art/tech001/tiles/tile_terrain_mud_02.png",
        "art/tech001/tiles/tile_terrain_mud_03.png", "art/tech001/tiles/tile_terrain_mud_04.png", "art/tech001/tiles/tile_terrain_mud_05.png",
        "art/tech001/tiles/tile_transition_grass_dirt_m00.png", "art/tech001/tiles/tile_transition_grass_dirt_m01.png", "art/tech001/tiles/tile_transition_grass_dirt_m02.png",
        "art/tech001/tiles/tile_transition_grass_dirt_m03.png", "art/tech001/tiles/tile_transition_grass_dirt_m04.png", "art/tech001/tiles/tile_transition_grass_dirt_m05.png",
        "art/tech001/tiles/tile_transition_grass_dirt_m06.png", "art/tech001/tiles/tile_transition_grass_dirt_m07.png", "art/tech001/tiles/tile_transition_grass_dirt_m08.png",
        "art/tech001/tiles/tile_transition_grass_dirt_m09.png", "art/tech001/tiles/tile_transition_grass_dirt_m10.png", "art/tech001/tiles/tile_transition_grass_dirt_m11.png",
        "art/tech001/tiles/tile_transition_grass_dirt_m12.png", "art/tech001/tiles/tile_transition_grass_dirt_m13.png", "art/tech001/tiles/tile_transition_grass_dirt_m14.png",
        "art/tech001/tiles/tile_transition_grass_dirt_m15.png", "art/tech001/tiles/tile_transition_grass_gravel_m00.png", "art/tech001/tiles/tile_transition_grass_gravel_m01.png",
        "art/tech001/tiles/tile_transition_grass_gravel_m02.png", "art/tech001/tiles/tile_transition_grass_gravel_m03.png", "art/tech001/tiles/tile_transition_grass_gravel_m04.png",
        "art/tech001/tiles/tile_transition_grass_gravel_m05.png", "art/tech001/tiles/tile_transition_grass_gravel_m06.png", "art/tech001/tiles/tile_transition_grass_gravel_m07.png",
        "art/tech001/tiles/tile_transition_grass_gravel_m08.png", "art/tech001/tiles/tile_transition_grass_gravel_m09.png", "art/tech001/tiles/tile_transition_grass_gravel_m10.png",
        "art/tech001/tiles/tile_transition_grass_gravel_m11.png", "art/tech001/tiles/tile_transition_grass_gravel_m12.png", "art/tech001/tiles/tile_transition_grass_gravel_m13.png",
        "art/tech001/tiles/tile_transition_grass_gravel_m14.png", "art/tech001/tiles/tile_transition_grass_gravel_m15.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m00.png",
        "art/tech001/tiles/tile_transition_gravel_flagstone_m01.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m02.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m03.png",
        "art/tech001/tiles/tile_transition_gravel_flagstone_m04.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m05.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m06.png",
        "art/tech001/tiles/tile_transition_gravel_flagstone_m07.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m08.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m09.png",
        "art/tech001/tiles/tile_transition_gravel_flagstone_m10.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m11.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m12.png",
        "art/tech001/tiles/tile_transition_gravel_flagstone_m13.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m14.png", "art/tech001/tiles/tile_transition_gravel_flagstone_m15.png",
        "art/tech001/tiles/tile_transition_flagstone_sand_m00.png", "art/tech001/tiles/tile_transition_flagstone_sand_m01.png", "art/tech001/tiles/tile_transition_flagstone_sand_m02.png",
        "art/tech001/tiles/tile_transition_flagstone_sand_m03.png", "art/tech001/tiles/tile_transition_flagstone_sand_m04.png", "art/tech001/tiles/tile_transition_flagstone_sand_m05.png",
        "art/tech001/tiles/tile_transition_flagstone_sand_m06.png", "art/tech001/tiles/tile_transition_flagstone_sand_m07.png", "art/tech001/tiles/tile_transition_flagstone_sand_m08.png",
        "art/tech001/tiles/tile_transition_flagstone_sand_m09.png", "art/tech001/tiles/tile_transition_flagstone_sand_m10.png", "art/tech001/tiles/tile_transition_flagstone_sand_m11.png",
        "art/tech001/tiles/tile_transition_flagstone_sand_m12.png", "art/tech001/tiles/tile_transition_flagstone_sand_m13.png", "art/tech001/tiles/tile_transition_flagstone_sand_m14.png",
        "art/tech001/tiles/tile_transition_flagstone_sand_m15.png", "art/tech001/tiles/tile_water_base_00.png", "art/tech001/tiles/tile_water_base_01.png",
        "art/tech001/tiles/tile_water_base_02.png", "art/tech001/tiles/tile_water_base_03.png", "art/tech001/tiles/tile_water_base_04.png",
        "art/tech001/tiles/tile_water_base_05.png", "art/tech001/tiles/tile_water_base_06.png", "art/tech001/tiles/tile_water_base_07.png",
        "art/tech001/tiles/tile_water_shore_m00.png", "art/tech001/tiles/tile_water_shore_m01.png", "art/tech001/tiles/tile_water_shore_m02.png",
        "art/tech001/tiles/tile_water_shore_m03.png", "art/tech001/tiles/tile_water_shore_m04.png", "art/tech001/tiles/tile_water_shore_m05.png",
        "art/tech001/tiles/tile_water_shore_m06.png", "art/tech001/tiles/tile_water_shore_m07.png", "art/tech001/tiles/tile_water_shore_m08.png",
        "art/tech001/tiles/tile_water_shore_m09.png", "art/tech001/tiles/tile_water_shore_m10.png", "art/tech001/tiles/tile_water_shore_m11.png",
        "art/tech001/tiles/tile_water_shore_m12.png", "art/tech001/tiles/tile_water_shore_m13.png", "art/tech001/tiles/tile_water_shore_m14.png",
        "art/tech001/tiles/tile_water_shore_m15.png", "art/tech001/tiles/tile_struct_cliff_edge_sw.png", "art/tech001/tiles/tile_struct_cliff_edge_se.png",
        "art/tech001/tiles/tile_struct_cliff_edge_sw_se.png", "art/tech001/tiles/tile_struct_cliff_top.png", "art/tech001/tiles/tile_struct_cliff_face_a.png",
        "art/tech001/tiles/tile_struct_cliff_face_b.png", "art/tech001/tiles/tile_struct_stairs_a.png", "art/tech001/tiles/tile_struct_stairs_b.png",
        "art/tech001/tiles/tile_struct_stairs_c.png", "art/tech001/tiles/tile_struct_stairs_d.png", "art/tech001/tiles/tile_struct_wall_a.png",
        "art/tech001/tiles/tile_struct_wall_b.png", "art/tech001/tiles/tile_struct_wall_corner.png", "art/tech001/tiles/tile_struct_wall_crenel_a.png",
        "art/tech001/tiles/tile_struct_wall_crenel_b.png", "art/tech001/tiles/tile_struct_wall_mossy.png", "art/tech001/tiles/tile_struct_wall_dark.png",
        "art/tech001/tiles/tile_struct_wall_low.png", "art/tech001/tiles/tile_struct_pillar_tall.png", "art/tech001/tiles/tile_struct_pillar_short.png",
        "art/tech001/tiles/tile_struct_pillar_broken.png", "art/tech001/tiles/tile_struct_post_wood.png", "art/tech001/tiles/tile_struct_arch_l.png",
        "art/tech001/tiles/tile_struct_arch_r.png", "art/tech001/tiles/tile_struct_bridge_deck.png", "art/tech001/tiles/tile_struct_bridge_rail_sw.png",
        "art/tech001/tiles/tile_struct_bridge_rail_se.png", "art/tech001/tiles/tile_struct_bridge_end.png", "art/tech001/tiles/tile_struct_channel_a.png",
        "art/tech001/tiles/tile_struct_channel_b.png", "art/tech001/tiles/tile_struct_channel_dark.png", "art/tech001/tiles/tile_struct_channel_end.png",
        "art/tech001/tiles/tile_building_wall_plaster_a.png", "art/tech001/tiles/tile_building_wall_plaster_b.png", "art/tech001/tiles/tile_building_wall_plaster_c.png",
        "art/tech001/tiles/tile_building_wall_plaster_d.png", "art/tech001/tiles/tile_building_wall_plaster_e.png", "art/tech001/tiles/tile_building_wall_plaster_window.png",
        "art/tech001/tiles/tile_building_wall_plaster_shutter.png", "art/tech001/tiles/tile_building_wall_plaster_door.png", "art/tech001/tiles/tile_building_wall_plaster_double_door.png",
        "art/tech001/tiles/tile_building_wall_plaster_arch_door.png", "art/tech001/tiles/tile_building_wall_stone_a.png", "art/tech001/tiles/tile_building_wall_stone_b.png",
        "art/tech001/tiles/tile_building_wall_stone_window.png", "art/tech001/tiles/tile_building_wall_stone_door.png", "art/tech001/tiles/tile_building_wall_plank_a.png",
        "art/tech001/tiles/tile_building_wall_plank_b.png", "art/tech001/tiles/tile_building_wall_rubble.png", "art/tech001/tiles/tile_building_corner_timber_l.png",
        "art/tech001/tiles/tile_building_corner_timber_r.png", "art/tech001/tiles/tile_building_corner_stone.png", "art/tech001/tiles/tile_building_roof_hip_a.png",
        "art/tech001/tiles/tile_building_roof_hip_b.png", "art/tech001/tiles/tile_building_roof_hip_c.png", "art/tech001/tiles/tile_building_roof_slate_a.png",
        "art/tech001/tiles/tile_building_roof_slate_b.png", "art/tech001/tiles/tile_building_roof_thatch.png", "art/tech001/tiles/tile_building_roof_ridge.png",
        "art/tech001/tiles/tile_building_roof_ridge_b.png", "art/tech001/tiles/tile_building_chimney.png", "art/tech001/tiles/tile_building_awning.png",
        "art/tech001/tiles/tile_building_awning_b.png", "art/tech001/tiles/tile_building_sign_board.png", "art/tech001/tiles/tile_building_lantern.png",
        "art/tech001/tiles/tile_building_wall_plaster_f.png", "art/tech001/tiles/tile_building_wall_stone_c.png", "art/tech001/tiles/tile_building_wall_rubble_b.png",
        "art/tech001/tiles/tile_building_corner_rubble.png", "art/tech001/tiles/tile_building_roof_hip_d.png", "art/tech001/tiles/tile_building_roof_ridge_c.png",
        "art/tech001/tiles/tile_building_lantern_b.png", "art/tech001/tiles/tile_building_sign_board_b.png", "art/tech001/tiles/tile_building_roof_flat_plank.png",
        "art/tech001/tiles/tile_building_roof_flat_tile.png", "art/tech001/tiles/tile_building_roof_flat_thatch.png", "art/tech001/tiles/tile_building_roof_flat_slate.png",
        "art/tech001/tiles/tile_dungeon_floor_00.png", "art/tech001/tiles/tile_dungeon_floor_01.png", "art/tech001/tiles/tile_dungeon_floor_02.png",
        "art/tech001/tiles/tile_dungeon_floor_03.png", "art/tech001/tiles/tile_dungeon_floor_04.png", "art/tech001/tiles/tile_dungeon_floor_05.png",
        "art/tech001/tiles/tile_dungeon_floor_06.png", "art/tech001/tiles/tile_dungeon_floor_07.png", "art/tech001/tiles/tile_dungeon_wall_00.png",
        "art/tech001/tiles/tile_dungeon_wall_01.png", "art/tech001/tiles/tile_dungeon_wall_02.png", "art/tech001/tiles/tile_dungeon_wall_03.png",
        "art/tech001/tiles/tile_dungeon_wall_04.png", "art/tech001/tiles/tile_dungeon_wall_05.png", "art/tech001/tiles/tile_dungeon_wall_06.png",
        "art/tech001/tiles/tile_dungeon_wall_07.png", "art/tech001/tiles/tile_dungeon_pillar_full.png", "art/tech001/tiles/tile_dungeon_pillar_broken.png",
        "art/tech001/tiles/tile_dungeon_pillar_base.png", "art/tech001/tiles/tile_dungeon_pillar_capital.png", "art/tech001/tiles/tile_dungeon_door_stone.png",
        "art/tech001/tiles/tile_dungeon_door_iron.png", "art/tech001/tiles/tile_dungeon_door_portcullis.png", "art/tech001/tiles/tile_dungeon_door_rune.png",
        "art/tech001/tiles/tile_dungeon_stairs_down.png", "art/tech001/tiles/tile_dungeon_stairs_up.png", "art/tech001/tiles/tile_dungeon_rubble.png",
        "art/tech001/tiles/tile_dungeon_rubble_b.png", "art/tech001/tiles/tile_dungeon_bones.png", "art/tech001/tiles/tile_dungeon_bones_b.png",
        "art/tech001/tiles/tile_dungeon_grate.png", "art/tech001/tiles/tile_dungeon_grate_b.png", "art/tech001/tiles/tile_decor_tree_oak_trunk.png",
        "art/tech001/tiles/tile_decor_tree_oak_canopy.png", "art/tech001/tiles/tile_decor_tree_pine_trunk.png", "art/tech001/tiles/tile_decor_tree_pine_canopy.png",
        "art/tech001/tiles/tile_decor_tree_birch_trunk.png", "art/tech001/tiles/tile_decor_tree_birch_canopy.png", "art/tech001/tiles/tile_decor_tree_wide_trunk.png",
        "art/tech001/tiles/tile_decor_tree_wide_canopy.png", "art/tech001/tiles/tile_decor_tree_dead_trunk.png", "art/tech001/tiles/tile_decor_tree_dead_canopy.png",
        "art/tech001/tiles/tile_decor_rock_00.png", "art/tech001/tiles/tile_decor_rock_01.png", "art/tech001/tiles/tile_decor_rock_02.png",
        "art/tech001/tiles/tile_decor_rock_03.png", "art/tech001/tiles/tile_decor_rock_04.png", "art/tech001/tiles/tile_decor_rock_05.png",
        "art/tech001/tiles/tile_decor_bush_a.png", "art/tech001/tiles/tile_decor_bush_b.png", "art/tech001/tiles/tile_decor_bush_berry.png",
        "art/tech001/tiles/tile_decor_bush_dry.png", "art/tech001/tiles/tile_decor_bush_small.png", "art/tech001/tiles/tile_decor_tuft_a.png",
        "art/tech001/tiles/tile_decor_tuft_b.png", "art/tech001/tiles/tile_decor_tuft_flower_white.png", "art/tech001/tiles/tile_decor_tuft_flower_yellow.png",
        "art/tech001/tiles/tile_decor_flower_white.png", "art/tech001/tiles/tile_decor_flower_blue.png", "art/tech001/tiles/tile_decor_flower_red.png",
        "art/tech001/tiles/tile_decor_barrel.png", "art/tech001/tiles/tile_decor_crate.png", "art/tech001/tiles/tile_decor_well.png",
        "art/tech001/tiles/tile_decor_fence_h.png", "art/tech001/tiles/tile_decor_fence_v.png", "art/tech001/tiles/tile_decor_cart.png",
        "art/tech001/tiles/tile_decor_lamp_post.png", "art/tech001/tiles/tile_decor_barrel_b.png", "art/tech001/tiles/tile_decor_crate_b.png",
        "art/tech001/tiles/tile_decor_rock_big.png", "art/tech001/tiles/tile_decor_bush_c.png", "art/tech001/tiles/tile_decor_tuft_c.png",
        "art/tech001/tiles/tile_decor_tuft_d.png", "art/tech001/tiles/tile_decor_flower_blue_b.png", "art/tech001/tiles/tile_decor_brazier_stand.png",
    )
    val TILE_W = intArrayOf(64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 48, 32, 64, 64, 64, 64, 64, 64, 32, 48, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 64, 104, 64, 96, 64, 88, 64, 112, 64, 96, 64, 64, 64, 64, 64, 64, 56, 56, 56, 56, 40, 32, 32, 32, 32, 32, 32, 32, 40, 40, 64, 64, 64, 72, 40, 40, 40, 72, 60, 32, 40, 32, 48)
    val TILE_H = intArrayOf(32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 60, 64, 68, 32, 76, 92, 67, 63, 70, 66, 82, 74, 82, 78, 86, 82, 82, 64, 104, 82, 88, 88, 100, 100, 60, 60, 60, 60, 48, 48, 48, 48, 68, 68, 66, 68, 72, 68, 68, 68, 68, 68, 68, 70, 68, 68, 66, 70, 68, 68, 68, 68, 62, 66, 58, 62, 66, 64, 40, 40, 66, 56, 56, 64, 56, 70, 64, 66, 68, 70, 40, 56, 64, 64, 64, 64, 64, 32, 32, 32, 32, 32, 32, 32, 32, 70, 74, 78, 70, 74, 78, 70, 74, 100, 82, 40, 44, 96, 96, 96, 96, 40, 62, 32, 32, 32, 32, 32, 32, 66, 92, 72, 100, 60, 84, 64, 84, 68, 76, 46, 46, 46, 46, 46, 46, 40, 40, 40, 40, 30, 24, 24, 24, 24, 24, 24, 24, 48, 44, 62, 40, 40, 52, 72, 48, 44, 56, 44, 24, 30, 24, 56)
    val TILE_AX = intArrayOf(32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 32, 52, 32, 48, 32, 44, 32, 56, 32, 48, 32, 32, 32, 32, 32, 32, 28, 28, 28, 28, 20, 16, 16, 16, 16, 16, 16, 16, 20, 20, 32, 32, 32, 36, 20, 20, 20, 36, 30, 16, 20, 16, 24)
    val TILE_AY = intArrayOf(16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 42, 46, 50, 16, 58, 74, 49, 45, 52, 48, 64, 56, 64, 60, 68, 64, 64, 46, 86, 64, 70, 70, 82, 82, 42, 42, 42, 42, 30, 30, 30, 30, 50, 50, 48, 50, 54, 50, 50, 50, 50, 50, 50, 52, 50, 50, 48, 52, 50, 50, 50, 50, 44, 48, 40, 44, 48, 46, 22, 22, 48, 38, 38, 46, 38, 52, 46, 48, 50, 52, 22, 38, 46, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 16, 52, 56, 60, 52, 56, 60, 52, 56, 82, 64, 22, 26, 78, 78, 78, 78, 22, 44, 16, 16, 16, 16, 16, 16, 62, 142, 68, 156, 56, 128, 60, 132, 64, 128, 34, 34, 34, 34, 34, 34, 36, 36, 36, 36, 26, 21, 21, 21, 21, 21, 21, 21, 44, 40, 56, 22, 22, 48, 70, 44, 40, 48, 40, 21, 27, 21, 54)
    val TILE_LAYER = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 3, 3, 0, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 4, 4, 4, 4, 4, 4, 4, 4, 3, 3, 3, 3, 3, 3, 3, 3, 3, 4, 4, 3, 3, 4, 4, 4, 4, 0, 0, 0, 0, 0, 0, 0, 0, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 0, 3, 5, 5, 5, 5, 5, 5, 3, 4, 3, 4, 3, 4, 3, 4, 3, 4, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 5, 5, 5, 5, 5, 5, 5, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 3, 5, 5, 5, 3)
    val TILE_FLAGS = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 4, 4, 4, 4, 4, 4, 4, 4, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 0, 0, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 0, 1, 0, 1, 0, 1, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)

    /** 재질 → 기본 변형 타일 인덱스. */
    val MAT_GRASS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
    val MAT_DIRT = intArrayOf(8, 9, 10, 11, 12, 13, 14, 15)
    val MAT_GRAVEL = intArrayOf(16, 17, 18, 19, 20, 21, 22, 23)
    val MAT_FLAGSTONE = intArrayOf(24, 25, 26, 27, 28, 29, 30, 31)
    val MAT_SAND = intArrayOf(32, 33, 34, 35, 36)
    val MAT_FOREST = intArrayOf(37, 38, 39, 40, 41)
    val MAT_MUD = intArrayOf(42, 43, 44, 45, 46, 47)
    val MAT_WATER = intArrayOf()

    /** 물 타일 8프레임(레거시 정적 물) + 물가 호안 16종(육지 이웃 마스크). */
    val WATER_FRAMES = intArrayOf(112, 113, 114, 115, 116, 117, 118, 119)
    val WATER_SHORE = intArrayOf(120, 121, 122, 123, 124, 125, 126, 127, 128, 129, 130, 131, 132, 133, 134, 135)

    /** 전이쌍: 재질 코드 두 개 → 마스크 16종 타일 인덱스. */
    val TRANS_A = intArrayOf(0, 0, 2, 3)
    val TRANS_B = intArrayOf(1, 2, 3, 4)
    val TRANS_TILES = arrayOf(
        intArrayOf(48, 49, 50, 51, 52, 53, 54, 55, 56, 57, 58, 59, 60, 61, 62, 63),
        intArrayOf(64, 65, 66, 67, 68, 69, 70, 71, 72, 73, 74, 75, 76, 77, 78, 79),
        intArrayOf(80, 81, 82, 83, 84, 85, 86, 87, 88, 89, 90, 91, 92, 93, 94, 95),
        intArrayOf(96, 97, 98, 99, 100, 101, 102, 103, 104, 105, 106, 107, 108, 109, 110, 111),
    )

    /** 루프 그룹(물·벽걸이 횃불·횃불 글로우·지주 화로·화로 글로우) 8프레임. */
    val LOOP_GROUPS = arrayOf("water", "torch_wall", "torch_wall_glow", "brazier", "brazier_glow")
    val LOOP_FPS = floatArrayOf(6.0f, 8.0f, 8.0f, 8.0f, 8.0f)
    val LOOP_FILES = arrayOf(
        arrayOf("art/tech001/loops/loop_water_00.png", "art/tech001/loops/loop_water_01.png", "art/tech001/loops/loop_water_02.png", "art/tech001/loops/loop_water_03.png", "art/tech001/loops/loop_water_04.png", "art/tech001/loops/loop_water_05.png", "art/tech001/loops/loop_water_06.png", "art/tech001/loops/loop_water_07.png"),
        arrayOf("art/tech001/loops/loop_torch_wall_00.png", "art/tech001/loops/loop_torch_wall_01.png", "art/tech001/loops/loop_torch_wall_02.png", "art/tech001/loops/loop_torch_wall_03.png", "art/tech001/loops/loop_torch_wall_04.png", "art/tech001/loops/loop_torch_wall_05.png", "art/tech001/loops/loop_torch_wall_06.png", "art/tech001/loops/loop_torch_wall_07.png"),
        arrayOf("art/tech001/loops/loop_torch_wall_glow_00.png", "art/tech001/loops/loop_torch_wall_glow_01.png", "art/tech001/loops/loop_torch_wall_glow_02.png", "art/tech001/loops/loop_torch_wall_glow_03.png", "art/tech001/loops/loop_torch_wall_glow_04.png", "art/tech001/loops/loop_torch_wall_glow_05.png", "art/tech001/loops/loop_torch_wall_glow_06.png", "art/tech001/loops/loop_torch_wall_glow_07.png"),
        arrayOf("art/tech001/loops/loop_brazier_00.png", "art/tech001/loops/loop_brazier_01.png", "art/tech001/loops/loop_brazier_02.png", "art/tech001/loops/loop_brazier_03.png", "art/tech001/loops/loop_brazier_04.png", "art/tech001/loops/loop_brazier_05.png", "art/tech001/loops/loop_brazier_06.png", "art/tech001/loops/loop_brazier_07.png"),
        arrayOf("art/tech001/loops/loop_brazier_glow_00.png", "art/tech001/loops/loop_brazier_glow_01.png", "art/tech001/loops/loop_brazier_glow_02.png", "art/tech001/loops/loop_brazier_glow_03.png", "art/tech001/loops/loop_brazier_glow_04.png", "art/tech001/loops/loop_brazier_glow_05.png", "art/tech001/loops/loop_brazier_glow_06.png", "art/tech001/loops/loop_brazier_glow_07.png"),
    )
    val LOOP_AX = intArrayOf(32, 32, 32, 32, 32, 32, 32, 32, 21, 21, 21, 21, 21, 21, 21, 21, 21, 21, 21, 21, 21, 21, 21, 21, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28, 28)
    val LOOP_AY = intArrayOf(16, 16, 16, 16, 16, 16, 16, 16, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 44, 62, 62, 62, 62, 62, 62, 62, 62, 34, 34, 34, 34, 34, 34, 34, 34)

    // ---------------------------------------------------------- 조회
    private val TILE_INDEX: HashMap<String, Int> = HashMap<String, Int>(TILE_COUNT * 2).apply {
        for (i in TILE_IDS.indices) put(TILE_IDS[i], i)
    }

    fun tileIndex(id: String): Int = TILE_INDEX[id] ?: -1

    /** 캐릭터 프레임 → (페이지, x, y). 모션 순서·방향·프레임이 표 순서대로 쌓여 있다. */
    fun charFrame(classIndex: Int, motionIndex: Int, dirIndex: Int, frame: Int): IntArray {
        val offset = motionOffset(motionIndex)
        // 모션 블록은 프레임 × 8방향으로 쌓인다(직업당 512프레임).
        val idx = offset + dirIndex * MOTION_FRAMES[motionIndex] + frame
        val perPage = CHAR_COLS * CHAR_COLS
        val page = (idx / perPage).coerceIn(0, CHAR_PAGES[0].size - 1)
        val within = idx % perPage
        return intArrayOf(page, (within % CHAR_COLS) * CHAR_CANVAS_W, (within / CHAR_COLS) * CHAR_CANVAS_H)
    }

    /** 모션 블록의 시작 프레임 인덱스(모션 앞선 블록 = 프레임 × 8방향 합). */
    fun motionOffset(motionIndex: Int): Int {
        var offset = 0
        for (i in 0 until motionIndex) offset += MOTION_FRAMES[i] * 8
        return offset
    }

    /** 접지 그림자 프레임 좌표(캐릭터와 같은 순서). */
    fun charShadow(motionIndex: Int, dirIndex: Int, frame: Int): IntArray {
        val offset = motionOffset(motionIndex)
        val idx = offset + dirIndex * MOTION_FRAMES[motionIndex] + frame
        val perPage = CHAR_COLS * CHAR_COLS
        val within = idx % perPage
        return intArrayOf((within % CHAR_COLS) * CHAR_SHADOW_W, (within / CHAR_COLS) * CHAR_SHADOW_H)
    }

    private fun pad2(v: Int): String = if (v < 10) "0" + v else v.toString()

    fun monsterFrame(monster: Int, dirIndex: Int, poseIndex: Int, frame: Int): String =
        "art/tech001/monsters/" + MON_KEYS[monster] + "/" + DIR_KEYS[dirIndex] + "/" + MON_POSES[poseIndex] + "_" + pad2(frame) + ".png"

    fun monsterShadow(monster: Int, dirIndex: Int, poseIndex: Int, frame: Int): String =
        "art/tech001/monsters/shadow/" + MON_KEYS[monster] + "/" + DIR_KEYS[dirIndex] + "/" + MON_POSES[poseIndex] + "_" + pad2(frame) + ".png"
}
