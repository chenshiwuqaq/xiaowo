-- Read only. Run after 10_extensions.sql and before 11_plugin_composition.sql on an existing plugin database.
-- Legacy copies have no immutable origin. Never infer ownership from a matching name.
SELECT t.user_id,t.id,CONCAT('user:',t.tool_id) AS runtime_id,
       COUNT(p.id) AS possible_sources,'personal_until_rebound' AS migration
FROM mn_ai_tool t LEFT JOIN mn_market_use u ON u.user_id=t.user_id
LEFT JOIN mn_market_plugin p ON p.id=u.plugin_id AND p.tool_id=t.tool_id
 AND BINARY p.system_prompt=BINARY t.system_prompt AND p.user_template <=> t.user_template
GROUP BY t.user_id,t.id,t.tool_id;
SELECT id,author_id,tool_id,status FROM mn_market_plugin ORDER BY author_id,id;
SELECT r.author_id,r.plugin_key,r.version,r.id AS release_id,COUNT(i.user_id) AS installs
FROM mn_ext_release r LEFT JOIN mn_ext_install i ON i.release_id=r.id
GROUP BY r.author_id,r.plugin_key,r.version,r.id;
SELECT 'knowledge' AS builtin UNION ALL SELECT 'references' UNION ALL SELECT 'tasks' UNION ALL SELECT 'outline' UNION ALL SELECT 'delivery';
