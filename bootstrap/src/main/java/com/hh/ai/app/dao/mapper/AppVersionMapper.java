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
package com.hh.ai.app.dao.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.hh.ai.app.dao.entity.AppVersionDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

public interface AppVersionMapper extends BaseMapper<AppVersionDO> {

    @Select("SELECT COALESCE(MAX(version_no), 0) FROM t_app_version WHERE room_id = #{roomId}")
    int selectMaxVersionNo(@Param("roomId") String roomId);

    @Select("SELECT * FROM t_app_version WHERE room_id = #{roomId} AND version_no = #{versionNo} LIMIT 1")
    AppVersionDO selectByVersionNo(@Param("roomId") String roomId, @Param("versionNo") int versionNo);
}
