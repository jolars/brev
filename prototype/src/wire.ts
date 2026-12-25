import { decode, encode, type ElementNode } from "wbxml";
import { activesync } from "wbxml/activesync";

export const userAgent = "Epost/0.1";
const policyType = "MS-EAS-Provisioning-WBXML";
export type Command = "Provision" | "FolderSync";

function element(
  namespace: string,
  name: string,
  ...children: (ElementNode | string)[]
): ElementNode {
  return {
    type: "element",
    namespace,
    name,
    children: children.map((child) =>
      typeof child === "string" ? { type: "text", value: child } : child,
    ),
  };
}

// Only the first phase of Provision. Acknowledging a policy requires enforcing it.
export function requestBody(command: Command) {
  const root =
    command === "FolderSync"
      ? element("FolderHierarchy", "FolderSync", element("FolderHierarchy", "SyncKey", "0"))
      : element(
          "Provision",
          "Provision",
          element(
            "Settings",
            "DeviceInformation",
            element(
              "Settings",
              "Set",
              element("Settings", "Model", "Desktop"),
              element("Settings", "OS", process.platform),
              element("Settings", "UserAgent", userAgent),
            ),
          ),
          element(
            "Provision",
            "Policies",
            element("Provision", "Policy", element("Provision", "PolicyType", policyType)),
          ),
        );
  return Buffer.from(encode({ type: "document", children: [root] }, activesync));
}

function children(parent: ElementNode, name?: string) {
  return parent.children.filter(
    (node): node is ElementNode =>
      node.type === "element" &&
      node.namespace === parent.namespace &&
      (!name || node.name === name),
  );
}

function required(parent: ElementNode, name: string) {
  const matches = children(parent, name);
  if (matches.length !== 1) throw new Error(`Expected one ${name} in the Exchange response.`);
  return matches[0];
}

function value(node: ElementNode) {
  const [first] = node.children;
  return first?.type === "text" && node.children.length === 1 ? first.value : "";
}

function status(parent: ElementNode) {
  const code = value(required(parent, "Status"));
  if (!/^\d{1,3}$/.test(code)) throw new Error("Invalid ActiveSync status.");
  return Number(code);
}

export function parseResponse(command: Command, bytes: Uint8Array) {
  const root = decode(bytes, activesync)?.children[0];
  const namespace = command === "FolderSync" ? "FolderHierarchy" : "Provision";
  if (root?.type !== "element" || root.name !== command || root.namespace !== namespace) {
    throw new Error(`Expected a ${command} response.`);
  }
  if (children(root, "RemoteWipe").length || children(root, "AccountOnlyRemoteWipe").length) {
    throw new Error("Exchange requested a wipe. Stopped without acting on it or acknowledging it.");
  }
  const code = status(root);
  if (command === "FolderSync" && [142, 143, 144].includes(code)) {
    return { kind: "needsPolicy" } as const;
  }
  if (code !== 1) throw new Error(`${command} failed with ActiveSync status ${code}.`);

  if (command === "FolderSync") {
    if (!value(required(root, "SyncKey"))) throw new Error("Missing folder synchronization key.");
    const changes = children(root, "Changes")[0];
    const added = changes ? children(changes, "Add") : [];
    // Count only folders explicitly identified as mail. Never log names or folder IDs.
    const mail = added.filter((folder) =>
      ["2", "3", "4", "5", "6", "12"].includes(value(required(folder, "Type"))),
    );
    return { kind: "folders", total: added.length, mail: mail.length } as const;
  }

  const policy = required(required(root, "Policies"), "Policy");
  const policyStatus = status(policy);
  if (policyStatus === 2) return { kind: "noPolicy" } as const;
  if (policyStatus !== 1) throw new Error(`Exchange returned policy status ${policyStatus}.`);
  if (value(required(policy, "PolicyType")) !== policyType)
    throw new Error("Unexpected policy type.");
  const document = required(required(policy, "Data"), "EASProvisionDoc");
  const settings = children(document).map((node) => {
    const text = value(node);
    // List policies can contain app names and hashes. Report the setting only.
    return [node.name, /^\d{1,10}$/.test(text) ? text : "(empty or omitted)"];
  });
  return { kind: "policy", settings: Object.fromEntries(settings) } as const;
}
