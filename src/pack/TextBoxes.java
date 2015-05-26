package pack;

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;

/**
 * Created by amulyau on 5/26/15.
 * This is a sample menu item (text boxes) plug in code that will show an input dialog asking for
 * name and message dialog with a simple hello message.
 *
 */
public class TextBoxes extends AnAction{

  public TextBoxes(){
    super ("Text _Boxes");

  }

  @Override
  public void actionPerformed(AnActionEvent e){
    Project project = e.getData(PlatformDataKeys.PROJECT);
    String txt = Messages.showInputDialog(project, "What is your name?", "Input your name",
                                          Messages.getQuestionIcon());
    Messages.showMessageDialog(project, "Hello, " + txt + "!\n Yaay!.", "Information",
                               Messages.getInformationIcon());
  }

}
