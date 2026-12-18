package kdec.ierp8.showcloud.showapp.operate;

import java.util.List;

import kd.bos.dataentity.entity.DynamicObject;
import kd.bos.dataentity.entity.DynamicObjectCollection;
import kd.bos.dataentity.resource.ResManager;
import kd.bos.entity.ExtendedDataEntity;
import kd.bos.entity.plugin.AbstractOperationServicePlugIn;
import kd.bos.entity.plugin.AddValidatorsEventArgs;
import kd.bos.entity.plugin.PreparePropertysEventArgs;
import kd.bos.entity.plugin.args.BeginOperationTransactionArgs;
import kd.bos.entity.validate.AbstractValidator;
import kd.bos.logging.Log;
import kd.bos.logging.LogFactory;

/**
 * 人员申请单提交操作插件（操作编码 submit）
 * 1. 校验附件面板（kdec_attachment）已上传身份证照片：附件分录中没有任何引用了有效附件基础资料的记录时，
 *    提示“附件不能为空”并取消提交；
 * 2. 校验通过后，在操作事务内将申请单单据状态（kdec_xd_status）置为“已提交”。
 * 提交操作由平台保存数据包，单据状态随提交操作一并落库；插件不读写模板单据状态 billstatus。
 */
public class XdApplySubmitOpPlugin extends AbstractOperationServicePlugIn {

    private static final Log logger = LogFactory.getLog(XdApplySubmitOpPlugin.class);

    /** 附件面板 */
    private static final String FIELD_ATTACHMENT = "kdec_attachment";
    /** 申请状态（下拉） */
    private static final String KEY_STATUS = "kdec_xd_status";

    /** 申请状态：已提交 */
    private static final String STATUS_SUBMITTED = "submitted";

    /** 附件分录行中引用附件基础资料 bd_attachment 的字段 */
    private static final String ATTACHMENT_REF_FIELD = "fbasedataid";

    private static final String RES_MODULE = "kdec_showapp";
    private static final String RES_ATTACHMENT_EMPTY = "XdApplySubmitOpPlugin_0";

    /**
     * 声明操作数据包需要加载的字段：附件面板、申请状态
     */
    @Override
    public void onPreparePropertys(PreparePropertysEventArgs e) {
        super.onPreparePropertys(e);
        List<String> fieldKeys = e.getFieldKeys();
        fieldKeys.add(FIELD_ATTACHMENT);
        fieldKeys.add(KEY_STATUS);
    }

    /**
     * 注册校验器：没有引用有效附件的记录时，附件不能为空，取消提交
     */
    @Override
    public void onAddValidators(AddValidatorsEventArgs e) {
        super.onAddValidators(e);
        // 匿名校验器：字段已在插件级 onPreparePropertys 中声明
        e.addValidator(new AbstractValidator() {
            @Override
            public void validate() {
                for (ExtendedDataEntity entity : getDataEntities()) {
                    DynamicObject dataEntity = entity.getDataEntity();
                    if (dataEntity == null) {
                        continue;
                    }
                    DynamicObjectCollection attachments = dataEntity.getDynamicObjectCollection(FIELD_ATTACHMENT);
                    int count = 0;
                    if (attachments != null) {
                        for (DynamicObject attachment : attachments) {
                            if (!isAttachmentReferenced(attachment)) {
                                // 未引用有效附件基础资料的记录不是有效附件，不计入
                                continue;
                            }
                            count++;
                        }
                    }
                    if (count == 0) {
                        addErrorMessage(entity, ResManager.loadKDString("附件不能为空",
                                RES_ATTACHMENT_EMPTY, RES_MODULE));
                    } else if (logger.isDebugEnabled()) {
                        logger.debug(String.format("人员申请单[%s]附件校验通过：附件 %s 个",
                                dataEntity.getPkValue(), count));
                    }
                }
            }
        });
    }

    /**
     * 事务内处理：校验通过后将申请单单据状态置为“已提交”，随提交操作的数据包一并保存
     */
    @Override
    public void beginOperationTransaction(BeginOperationTransactionArgs e) {
        super.beginOperationTransaction(e);
        DynamicObject[] dataEntities = e.getDataEntities();
        if (dataEntities == null || dataEntities.length == 0) {
            return;
        }
        for (DynamicObject dataEntity : dataEntities) {
            if (dataEntity == null) {
                continue;
            }
            dataEntity.set(KEY_STATUS, STATUS_SUBMITTED);
        }
    }

    /**
     * 判断附件分录行是否引用了有效附件：附件面板为多选基础资料属性，分录行只是对附件基础资料 bd_attachment 的引用
     *
     * @param attachmentRow 附件分录行
     * @return 引用了有效附件时返回 true
     */
    private boolean isAttachmentReferenced(DynamicObject attachmentRow) {
        if (attachmentRow == null) {
            return false;
        }
        DynamicObject bdAttachment = attachmentRow.getDynamicObject(ATTACHMENT_REF_FIELD);
        if (bdAttachment == null) {
            return false;
        }
        Object pkValue = bdAttachment.getPkValue();
        return pkValue instanceof Number && ((Number) pkValue).longValue() > 0L;
    }
}
