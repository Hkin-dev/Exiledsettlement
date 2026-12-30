execute unless loaded ~-9 ~ ~-36 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~-9 ~ ~-20 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~-9 ~ ~-4 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~-9 ~ ~12 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~-9 ~ ~28 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~-9 ~ ~39 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~7 ~ ~-36 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~7 ~ ~-20 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~7 ~ ~-4 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~7 ~ ~12 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~7 ~ ~28 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~7 ~ ~39 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~12 ~ ~-36 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~12 ~ ~-20 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~12 ~ ~-4 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~12 ~ ~12 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~12 ~ ~28 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
execute unless loaded ~12 ~ ~39 run return run tellraw @s {"text":"展区尚有区块未载入。请在空地中心等候加载，或调高视距后重试。","color":"yellow"}
# 矮柱路灯
place template exiledsettlement:review_20261127/lamp_small ~-6 ~-1 ~-36 clockwise_90
setblock ~-5 ~ ~-36 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"矮柱路灯"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"矮柱路灯"}','{"text":"街道地物"}','{"text":""}']}} keep
# 悬臂路灯
place template exiledsettlement:review_20261127/lamp_arm ~6 ~-1 ~-34 counterclockwise_90
setblock ~5 ~ ~-36 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"悬臂路灯"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"悬臂路灯"}','{"text":"街道地物"}','{"text":""}']}} keep
# 双臂路灯
place template exiledsettlement:review_20261127/lamp_double ~-6 ~-1 ~-31 clockwise_90
setblock ~-5 ~ ~-31 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"双臂路灯"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"双臂路灯"}','{"text":"街道地物"}','{"text":""}']}} keep
# 木制长椅
place template exiledsettlement:review_20261127/bench ~6 ~-1 ~-25 counterclockwise_90
setblock ~5 ~ ~-29 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"木制长椅"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"木制长椅"}','{"text":"街道地物"}','{"text":""}']}} keep
# 双面路牌
place template exiledsettlement:review_20261127/signpost ~-6 ~-1 ~-22 clockwise_90
setblock ~-5 ~ ~-22 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"双面路牌"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"双面路牌"}','{"text":"街道地物"}','{"text":""}']}} keep
# 街角花坛
place template exiledsettlement:review_20261127/flowerbed ~6 ~-1 ~-16 counterclockwise_90
setblock ~5 ~ ~-20 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"街角花坛"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"街角花坛"}','{"text":"街道地物"}','{"text":""}']}} keep
# 有顶水井
place template exiledsettlement:review_20261127/well ~-6 ~-1 ~-15 clockwise_90
setblock ~-5 ~ ~-15 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"有顶水井"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"有顶水井"}','{"text":"街道地物"}','{"text":""}']}} keep
# 小型柴棚
place template exiledsettlement:review_20261127/woodshed ~6 ~-1 ~-6 counterclockwise_90
setblock ~5 ~ ~-11 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"小型柴棚"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"小型柴棚"}','{"text":"街道地物"}','{"text":""}']}} keep
# 码木垛
place template exiledsettlement:review_20261127/woodpile ~-6 ~-1 ~-6 clockwise_90
setblock ~-5 ~ ~-6 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"码木垛"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"码木垛"}','{"text":"街道地物"}','{"text":""}']}} keep
# 路旁工桌
place template exiledsettlement:review_20261127/workbench ~6 ~-1 ~2 counterclockwise_90
setblock ~5 ~ ~-1 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"路旁工桌"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"路旁工桌"}','{"text":"街道地物"}','{"text":""}']}} keep
# 工具架
place template exiledsettlement:review_20261127/toolrack ~-6 ~-1 ~3 clockwise_90
setblock ~-5 ~ ~3 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"工具架"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"工具架"}','{"text":"街道地物"}','{"text":""}']}} keep
# 晾衣架
place template exiledsettlement:review_20261127/laundry ~6 ~-1 ~11 counterclockwise_90
setblock ~5 ~ ~7 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"晾衣架"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"晾衣架"}','{"text":"街道地物"}','{"text":""}']}} keep
# 林间石景
place template exiledsettlement:review_20261127/natural_patch ~-6 ~-1 ~11 clockwise_90
setblock ~-5 ~ ~11 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"林间石景"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"林间石景"}','{"text":"街道地物"}','{"text":""}']}} keep
# 堆肥角
place template exiledsettlement:review_20261127/composter ~6 ~-1 ~17 counterclockwise_90
setblock ~5 ~ ~16 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"堆肥角"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"堆肥角"}','{"text":"街道地物"}','{"text":""}']}} keep
# 干草垛
place template exiledsettlement:review_20261127/hay ~-6 ~-1 ~19 clockwise_90
setblock ~-5 ~ ~19 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"干草垛"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"干草垛"}','{"text":"街道地物"}','{"text":""}']}} keep
# 花车
place template exiledsettlement:review_20261127/flower_cart ~6 ~-1 ~26 counterclockwise_90
setblock ~5 ~ ~22 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"花车"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"花车"}','{"text":"街道地物"}','{"text":""}']}} keep
# 晒网架
place template exiledsettlement:review_20261127/net_rack ~-6 ~-1 ~26 clockwise_90
setblock ~-5 ~ ~26 minecraft:oak_sign[rotation=12]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"晒网架"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"晒网架"}','{"text":"街道地物"}','{"text":""}']}} keep
# 鱼摊
place template exiledsettlement:review_20261127/fish_stall ~6 ~-1 ~35 counterclockwise_90
setblock ~5 ~ ~31 minecraft:oak_sign[rotation=4]{is_waxed:1b,front_text:{messages:['{"text":""}','{"text":"鱼摊"}','{"text":"街道地物"}','{"text":""}']},back_text:{messages:['{"text":""}','{"text":"鱼摊"}','{"text":"街道地物"}','{"text":""}']}} keep
tellraw @s {"text": "街道地物 · 18 件展品。沿南北中街参观，地牌标出每件名称。", "color": "gold"}
