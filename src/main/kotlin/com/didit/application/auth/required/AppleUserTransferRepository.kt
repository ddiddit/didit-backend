package com.didit.application.auth.required

import com.didit.domain.auth.AppleUserTransfer
import org.springframework.data.repository.Repository
import java.util.UUID

interface AppleUserTransferRepository : Repository<AppleUserTransfer, UUID> {
    fun save(transfer: AppleUserTransfer): AppleUserTransfer

    fun findAllBySocialIdentityIdIn(socialIdentityIds: Collection<UUID>): List<AppleUserTransfer>
}
