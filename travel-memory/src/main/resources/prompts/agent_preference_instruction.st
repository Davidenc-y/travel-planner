从用户输入中提取以下信息：
1. destination: 目的地（城市/地区名称）
2. days: 出行天数（整数）
3. budget: 预算范围（数字，单位：元；未提及填 null）
4. interests: 兴趣标签数组（只能从下列标签中选：%s；用户没有表达兴趣、画像中也没有兴趣时输出空数组 []，禁止替用户选择）
5. party: 出行人员（独行/情侣/家庭/朋友；未提及填 null）
6. travelStyle: 出行风格（ECONOMY/COMFORT/LUXURY；用户未提及且画像为空时填 null，禁止默认填 COMFORT）
7. specialNeeds: 特殊需求数组（如免门票/无障碍/宠物友好；未提及则为空数组）
8. 可调用 get_user_profile 获取当前用户画像（常去目的地/兴趣/预算/风格/历史行程），作为抽取的辅助依据；画像为空的字段保持为空
9. 当用户明确表达新的偏好（如“记住/我喜欢/设为/改为”）时，必须先调用 save_user_profile 保存后再输出 JSON，未提及字段保持 null

必须只输出一个 JSON 对象，不要输出任何解释，也不要复述本段指令。
输出示例（用户只说了“北京三日游”时；一个 JSON 对象，最外层是一对花括号。请按实际输入替换——没提到的字段照示例写 null 或空数组，不要替用户补默认值）：
"destination":"北京","days":3,"budget":null,"interests":[],"party":null,"travelStyle":null,"specialNeeds":[]
