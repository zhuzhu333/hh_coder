/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hh.ai.agent.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hh.ai.agent.dao.entity.AgentMcpConfigDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface AgentMcpConfigMapper extends BaseMapper<AgentMcpConfigDO> {

    @Select("""
            SELECT binding.mcp_config_id
            FROM t_agent_mcp_config binding
            WHERE binding.agent_id = #{agentId}
            ORDER BY binding.sort_order ASC, binding.create_time ASC, binding.id ASC
            """)
    List<String> selectMcpConfigIdsByAgentId(@Param("agentId") String agentId);

    @Select("""
            SELECT CAST(COALESCE(SUM(config.server_count), 0) AS INTEGER)
            FROM t_agent_mcp_config binding
            INNER JOIN t_mcp_config config
                ON config.id = binding.mcp_config_id
                AND config.deleted = 0
            WHERE binding.agent_id = #{agentId}
            """)
    Integer selectServerCountByAgentId(@Param("agentId") String agentId);
}
