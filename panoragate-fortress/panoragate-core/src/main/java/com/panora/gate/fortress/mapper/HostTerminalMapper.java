package com.panora.gate.fortress.mapper;

import com.panora.gate.fortress.model.HostTerminalModels.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

public interface HostTerminalMapper {
    @Select("SELECT preference_item,preference_value FROM pg_user_preference WHERE user_id=#{userId} AND preference_type='TERMINAL'")
    List<Preference> preferences(Long userId);

    @Insert("""
            INSERT INTO pg_user_preference (user_id,preference_type,preference_item,preference_value)
            VALUES (#{userId},'TERMINAL',#{item},#{value}) ON DUPLICATE KEY UPDATE preference_value=#{value}
            """)
    void savePreference(@Param("userId") Long userId, @Param("item") String item, @Param("value") String value);

    @Select("SELECT id,name,group_name,command_text FROM pg_terminal_command_snippet WHERE user_id=#{userId} ORDER BY updated_at DESC,id")
    List<Snippet> snippets(Long userId);

    @Insert("INSERT INTO pg_terminal_command_snippet (id,user_id,name,group_name,command_text) VALUES (#{snippet.id},#{userId},#{snippet.name},#{snippet.group},#{snippet.command})")
    void insertSnippet(@Param("userId") Long userId, @Param("snippet") Snippet snippet);

    @Update("""
            UPDATE pg_terminal_command_snippet SET name=#{snippet.name},group_name=#{snippet.group},command_text=#{snippet.command},updated_at=CURRENT_TIMESTAMP(6)
            WHERE user_id=#{userId} AND id=#{snippet.id}
            """)
    int updateSnippet(@Param("userId") Long userId, @Param("snippet") Snippet snippet);

    @Delete("DELETE FROM pg_terminal_command_snippet WHERE user_id=#{userId} AND id=#{id}")
    int deleteSnippet(@Param("userId") Long userId, @Param("id") String id);

    List<Target> favorites(@Param("userId") Long userId);

    @Insert("""
            INSERT INTO pg_terminal_favorite (user_id,endpoint_id,asset_ip_id) VALUES (#{userId},#{endpointId},#{ipId})
            ON DUPLICATE KEY UPDATE endpoint_id=#{endpointId}
            """)
    void addFavorite(@Param("userId") Long userId, @Param("endpointId") String endpointId, @Param("ipId") String ipId);

    @Delete("DELETE FROM pg_terminal_favorite WHERE user_id=#{userId} AND endpoint_id=#{endpointId} AND asset_ip_id=#{ipId}")
    void deleteFavorite(@Param("userId") Long userId, @Param("endpointId") String endpointId, @Param("ipId") String ipId);

    List<Recent> recent(@Param("userId") Long userId);
}
