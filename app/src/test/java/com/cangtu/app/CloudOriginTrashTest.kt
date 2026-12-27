package com.cangtu.app

import com.cangtu.app.data.CloudBackupEntity
import com.cangtu.app.data.CloudBackupManager
import com.cangtu.app.data.HiddenPhotoEntity
import com.cangtu.app.data.PhotoCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudOriginTrashTest {

    private val sha = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
    private val hashName = "$sha.jpg"

    private fun item(
        mediaId: Long,
        fileName: String,
        source: Int,
        category: PhotoCategory = PhotoCategory.ANIME,
        size: Long = 100,
    ) = HiddenPhotoEntity(
        hiddenPath = "/storage/emulated/0/Pictures/.PrivateAlbum/${category.label}/$fileName",
        originalPath = "/storage/emulated/0/Pictures/$fileName",
        displayName = fileName,
        category = category.key,
        mediaId = mediaId,
        size = size,
        dateModified = 0,
        hiddenAt = 0,
        source = source,
    )

    private fun cloud(
        name: String,
        category: String = PhotoCategory.ANIME.label,
        fileId: String = "fid-1",
        size: Long = 100,
    ) = CloudBackupManager.CloudFile(category, fileId, name, size)

    @Test
    fun localOriginPhotoIsNeverTrashedWhenCloudIsEmpty() {
        val local = item(1, "IMG_1.jpg", HiddenPhotoEntity.SOURCE_LOCAL)
        val gone = CloudBackupManager.cloudOriginalsMissingFromCloud(
            listOf(local), emptyMap(), emptyList(),
        )
        assertTrue(gone.isEmpty())
    }

    @Test
    fun cloudOriginPhotoIsTrashedWhenCloudFileMissing() {
        val downloaded = item(-1, hashName, HiddenPhotoEntity.SOURCE_CLOUD)
        val gone = CloudBackupManager.cloudOriginalsMissingFromCloud(
            listOf(downloaded), emptyMap(), listOf(cloud("other.jpg", fileId = "fid-2")),
        )
        assertEquals(listOf(downloaded), gone)
    }

    @Test
    fun cloudOriginPhotoIsKeptWhenSameHashExistsInAnotherCategory() {
        val downloaded = item(-1, hashName, HiddenPhotoEntity.SOURCE_CLOUD, category = PhotoCategory.ANIME)
        val gone = CloudBackupManager.cloudOriginalsMissingFromCloud(
            listOf(downloaded), emptyMap(),
            listOf(cloud(hashName, category = PhotoCategory.OTHER.label)),
        )
        assertTrue(gone.isEmpty())
    }

    @Test
    fun cloudOriginPhotoIsKeptWhenRecordFileIdStillInCloud() {
        // 云端名字被改过，但记录里的 fileId 仍能对上
        val downloaded = item(-1, hashName, HiddenPhotoEntity.SOURCE_CLOUD)
        val record = CloudBackupEntity(
            mediaId = -1,
            name = hashName,
            size = 100,
            sha256 = sha,
            category = PhotoCategory.ANIME.key,
            remoteFileId = "fid-9",
            remoteName = "renamed.jpg",
            backedUpAt = 0,
        )
        val gone = CloudBackupManager.cloudOriginalsMissingFromCloud(
            listOf(downloaded), mapOf(-1L to record),
            listOf(cloud("renamed.jpg", fileId = "fid-9")),
        )
        assertTrue(gone.isEmpty())
    }

    @Test
    fun sizeMismatchDoesNotCountAsSameCloudFile() {
        val downloaded = item(-1, hashName, HiddenPhotoEntity.SOURCE_CLOUD, size = 100)
        val gone = CloudBackupManager.cloudOriginalsMissingFromCloud(
            listOf(downloaded), emptyMap(),
            listOf(cloud(hashName, size = 999)),
        )
        assertEquals(listOf(downloaded), gone)
    }

    private fun record(mediaId: Long, remoteName: String = hashName, fileId: String = "fid-1") =
        CloudBackupEntity(
            mediaId = mediaId,
            name = remoteName,
            size = 100,
            sha256 = sha,
            category = PhotoCategory.ANIME.key,
            remoteFileId = fileId,
            remoteName = remoteName,
            backedUpAt = 0,
        )

    @Test
    fun uploadedLocalMissingFromCloudIsCandidateForButton() {
        val uploaded = item(1, hashName, HiddenPhotoEntity.SOURCE_LOCAL)
        val gone = CloudBackupManager.uploadedLocalsMissingFromCloud(
            listOf(uploaded),
            mapOf(1L to record(1)),
            listOf(cloud("other.jpg", fileId = "fid-2")),
        )
        assertEquals(listOf(uploaded), gone)
    }

    @Test
    fun neverUploadedLocalIsNotCandidateForButton() {
        val neverUploaded = item(1, hashName, HiddenPhotoEntity.SOURCE_LOCAL)
        val gone = CloudBackupManager.uploadedLocalsMissingFromCloud(
            listOf(neverUploaded), emptyMap(), emptyList(),
        )
        assertTrue(gone.isEmpty())
    }

    @Test
    fun uploadedLocalStillInCloudIsNotCandidateForButton() {
        val uploaded = item(1, hashName, HiddenPhotoEntity.SOURCE_LOCAL)
        val gone = CloudBackupManager.uploadedLocalsMissingFromCloud(
            listOf(uploaded),
            mapOf(1L to record(1)),
            listOf(cloud(hashName, category = PhotoCategory.OTHER.label)),
        )
        assertTrue(gone.isEmpty())
    }

    @Test
    fun cloudOriginPhotoIsNotInUploadedLocalCandidates() {
        val downloaded = item(-1, hashName, HiddenPhotoEntity.SOURCE_CLOUD)
        val gone = CloudBackupManager.uploadedLocalsMissingFromCloud(
            listOf(downloaded), mapOf(-1L to record(-1)), emptyList(),
        )
        assertTrue(gone.isEmpty())
    }

    @Test
    fun localMatchedByCloudHashWithoutRecordBecomesCloudSource() {
        val local = item(1, hashName, HiddenPhotoEntity.SOURCE_LOCAL)
        val matched = CloudBackupManager.localItemsMatchedCloudByHash(
            listOf(local), emptyMap(),
            listOf(cloud(hashName, category = PhotoCategory.OTHER.label)),
        )
        assertEquals(listOf(local), matched)
    }

    @Test
    fun uploadedLocalAlreadyHasRecordSoIsNotRemarkedAsCloudSource() {
        val local = item(1, hashName, HiddenPhotoEntity.SOURCE_LOCAL)
        val matched = CloudBackupManager.localItemsMatchedCloudByHash(
            listOf(local),
            mapOf(1L to record(1)),
            listOf(cloud(hashName)),
        )
        assertTrue(matched.isEmpty())
    }

    @Test
    fun cloudOriginLocalIsNotRemarkedAgain() {
        val downloaded = item(-1, hashName, HiddenPhotoEntity.SOURCE_CLOUD)
        val matched = CloudBackupManager.localItemsMatchedCloudByHash(
            listOf(downloaded), emptyMap(), listOf(cloud(hashName)),
        )
        assertTrue(matched.isEmpty())
    }

    @Test
    fun duplicateLocalPhotosShareOneRemoteFileId() {
        val a = item(1, "a.jpg", HiddenPhotoEntity.SOURCE_LOCAL)
        val b = item(2, "b.jpg", HiddenPhotoEntity.SOURCE_LOCAL)
        val records = mapOf(1L to record(1), 2L to record(2))
        assertEquals(setOf("fid-1"), CloudBackupManager.referencedRemoteFileIds(listOf(a, b), records))
        // 只剩一张时，不能把它共用的云端文件当成可删除
        assertEquals(setOf("fid-1"), CloudBackupManager.referencedRemoteFileIds(listOf(b), records))
        assertTrue(CloudBackupManager.referencedRemoteFileIds(listOf(a), emptyMap()).isEmpty())
    }

    @Test
    fun autoUploadSkipsUploadedButCloudDeletedPhotos() {
        val cloudDeleted = item(1, hashName, HiddenPhotoEntity.SOURCE_LOCAL)
        val neverUploaded = item(2, "new.jpg", HiddenPhotoEntity.SOURCE_LOCAL)
        val records = mapOf(1L to record(1))
        val cloudFiles = listOf(cloud("other.jpg", fileId = "fid-2"))

        // 手动上传：两张都缺，都要上传
        assertEquals(
            listOf(cloudDeleted, neverUploaded),
            CloudBackupManager.pendingUploadItems(listOf(cloudDeleted, neverUploaded), records, cloudFiles, skipCloudDeleted = false),
        )
        // 自动上传：只传从未上传过的新照片，不重传上传过但云端已删除的那张
        assertEquals(
            listOf(neverUploaded),
            CloudBackupManager.pendingUploadItems(listOf(cloudDeleted, neverUploaded), records, cloudFiles, skipCloudDeleted = true),
        )
        // 已经在云端的照片两种模式都不上传
        val backedUp = item(3, hashName, HiddenPhotoEntity.SOURCE_LOCAL)
        assertTrue(
            CloudBackupManager.pendingUploadItems(listOf(backedUp), mapOf(3L to record(3)), listOf(cloud(hashName))).isEmpty(),
        )
    }
}
