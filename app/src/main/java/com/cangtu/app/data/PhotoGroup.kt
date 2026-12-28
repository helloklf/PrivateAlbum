package com.cangtu.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 手动成组的「分组」记录；成员关系在 [PhotoGroupItemEntity] 里按 mediaId 唯一保存 */
@Entity(tableName = "photo_groups")
data class PhotoGroupEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val coverMediaId: Long? = null,
    val createdAt: Long,
)

/** 分组与照片的对应关系；一张照片只属于一个手动分组（重新成组会把它移到新分组） */
@Entity(tableName = "photo_group_items")
data class PhotoGroupItemEntity(
    @PrimaryKey val mediaId: Long,
    val groupId: Long,
)

/** 首页展示用的手动分组：成员只包含当前仍在本机相册里的照片 */
data class PhotoGroup(
    val id: Long,
    val name: String,
    val memberIds: List<Long>,
    val coverMediaId: Long,
    val createdAt: Long,
)
