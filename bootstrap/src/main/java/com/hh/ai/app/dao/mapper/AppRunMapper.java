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
import com.hh.ai.app.dao.entity.AppRunDO;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.Date;
import java.util.List;

public interface AppRunMapper extends BaseMapper<AppRunDO> {

    @Select("SELECT * FROM t_app_run WHERE room_id = #{roomId} "
            + "AND status IN ('QUEUED','PREPARING','RUNNING','VERIFYING','SAVING') "
            + "ORDER BY create_time DESC LIMIT 1")
    AppRunDO selectActiveByRoom(@Param("roomId") String roomId);

    @Select("SELECT * FROM t_app_run WHERE status IN ('QUEUED','PREPARING','RUNNING','VERIFYING','SAVING') "
            + "ORDER BY create_time ASC")
    List<AppRunDO> selectAllActive();

    @Select("SELECT * FROM t_app_run WHERE room_id = #{roomId} AND client_request_id = #{clientRequestId} "
            + "ORDER BY create_time ASC LIMIT 1")
    AppRunDO selectByClientRequestId(@Param("roomId") String roomId,
                                     @Param("clientRequestId") String clientRequestId);

    /**
     * Atomically cancels a run that is still QUEUED and has no execution yet.
     *
     * @return affected rows (1 when cancelled, 0 when the run already left QUEUED)
     */
    @Update("UPDATE t_app_run SET status = 'CANCELLED', error_code = 'CANCELLED', "
            + "error_message = #{message}, end_time = #{endTime}, updated_time = CURRENT_TIMESTAMP "
            + "WHERE id = #{id} AND status = 'QUEUED'")
    int cancelQueued(@Param("id") String id, @Param("message") String message, @Param("endTime") Date endTime);
}
