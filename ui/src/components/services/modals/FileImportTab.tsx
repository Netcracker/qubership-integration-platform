import { Typography, Upload } from "antd";
import { message } from "../../../misc/antd-app";
import { validateFiles } from "../utils";
import { OverridableIcon } from "../../../icons/IconProvider";
import uploadStyles from "../../modal/ScrollableUpload.module.css";

const SUPPORTED_EXTENSIONS = [
  ".json",
  ".yaml",
  ".yml",
  ".xml",
  ".wsdl",
  ".xsd",
  ".graphql",
  ".graphqls",
  ".gql",
  ".proto",
  ".zip",
];

export type SelectedFile = File & { uid: string };

interface Props {
  files: SelectedFile[];
  onChange: (files: SelectedFile[]) => void;
}

export function FileImportTab({ files, onChange }: Props) {
  return (
    <div>
      <div style={{ marginBottom: 16 }}>
        <Typography.Text type="secondary">
          Supported file types: {SUPPORTED_EXTENSIONS.join(", ")}
        </Typography.Text>
        <br />
        <Typography.Text type="secondary">
          Maximum file size: 25MB per file
        </Typography.Text>
      </div>
      <Upload.Dragger
        className={uploadStyles.scrollableUpload}
        name="files"
        multiple
        accept={SUPPORTED_EXTENSIONS.join(",")}
        beforeUpload={(_file, fileList) => {
          if (_file !== fileList[0]) return false;
          const validation = validateFiles(fileList, SUPPORTED_EXTENSIONS);
          if (validation.valid) onChange(fileList);
          else message.warning(validation.message);
          return false;
        }}
        showUploadList={files.length > 0 ? { showRemoveIcon: true } : false}
        onRemove={(file) => {
          onChange(files.filter((f) => f.uid !== file.uid));
          return true;
        }}
        fileList={files.map(({ uid, name }) => ({ uid, name }))}
      >
        <p className="ant-upload-drag-icon">
          <OverridableIcon name="inbox" />
        </p>
        <p className="ant-upload-text">
          Drag one or more API definition files or click to choose
        </p>
      </Upload.Dragger>
    </div>
  );
}
