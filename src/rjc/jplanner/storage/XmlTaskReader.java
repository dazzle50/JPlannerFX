/**************************************************************************
 *  Copyright (C) 2026 by Richard Crook                                   *
 *  https://github.com/dazzle50/JPlannerFX                                *
 *                                                                        *
 *  This program is free software: you can redistribute it and/or modify  *
 *  it under the terms of the GNU General Public License as published by  *
 *  the Free Software Foundation, either version 3 of the License, or     *
 *  (at your option) any later version.                                   *
 *                                                                        *
 *  This program is distributed in the hope that it will be useful,       *
 *  but WITHOUT ANY WARRANTY; without even the implied warranty of        *
 *  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the         *
 *  GNU General Public License for more details.                          *
 *                                                                        *
 *  You should have received a copy of the GNU General Public License     *
 *  along with this program.  If not, see http://www.gnu.org/licenses/    *
 **************************************************************************/

package rjc.jplanner.storage;

import java.io.IOException;

import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import rjc.jplanner.plan.Plan;
import rjc.jplanner.plan.TimeSpan;
import rjc.jplanner.plan.tasks.Task;
import rjc.jplanner.plan.tasks.Tasks;
import rjc.jplanner.plan.tasks.TaskType;
import rjc.table.Utils;
import rjc.table.data.types.DateTime;

/*************************************************************************************************/
/*********************** Loading task rows and references from tasks-data ***********************/
/*************************************************************************************************/

final class XmlTaskReader
{
  private final Tasks           m_tasks;        // task collection populated by this section
  private final XMLStreamReader m_xml;          // cursor positioned at the tasks-data section
  private final String[]        m_predecessors; // predecessor text deferred until all task rows exist
  private final String[]        m_resources;    // resource assignment text deferred until the outline is loaded
  private final int[]           m_indents;      // indentation per task ID for outline validation
  private final boolean[]       m_seen;         // task IDs already read, including explicit blank rows

  /***************************************** constructor *****************************************/
  XmlTaskReader( Plan plan, XMLStreamReader xml ) throws IOException
  {
    // allocate state for one tasks-data section after validating its count
    m_tasks = plan.getTasks();
    m_xml = xml;

    int count = XmlTraversal.readCount( xml );
    if ( count == 0 )
      throw new IOException( "Task count must include project task 0" );
    if ( !m_tasks.isEmpty() )
      throw new IOException( "Duplicate tasks-data section" );

    m_predecessors = new String[count];
    m_resources = new String[count];
    m_indents = new int[count];
    m_seen = new boolean[count];
  }

  /******************************************** read *********************************************/
  boolean read() throws IOException, XMLStreamException
  {
    // pre-size with blank tasks so processTask can populate by id in any order
    int count = m_indents.length;
    for ( int id = 0; id < count; id++ )
      m_tasks.add( new Task() );

    while ( m_xml.hasNext() )
    {
      m_xml.next();
      if ( m_xml.isEndElement() && m_xml.getLocalName().equals( XmlLabels.XML_TASK_DATA ) )
      {
        // missing indent attributes retain zero; validate only after all titles and row positions are known
        m_tasks.setIndents( m_indents );

        // now that every task slot is populated, cross-references can finally be resolved
        boolean discardedReferences = false;
        for ( int id = 0; id < count; id++ )
        {
          discardedReferences |= applyTaskReference( id, Task.FIELD.Predecessors, m_predecessors[id] );
          discardedReferences |= applyTaskReference( id, Task.FIELD.Resources, m_resources[id] );
        }
        return discardedReferences;
      }
      if ( !m_xml.isStartElement() )
        continue;

      String element = m_xml.getLocalName();
      if ( !element.equals( XmlLabels.XML_TASK ) )
      {
        // only task elements are expected directly inside tasks-data
        Utils.trace( "Unhandled element '" + element + "' inside '" + XmlLabels.XML_TASK_DATA + "'" );
        XmlTraversal.skipElement( m_xml );
        continue;
      }

      processTask();
    }

    // ran out of stream before finding the closing tag - malformed xml
    throw new IOException( "Failed to find end of element '" + XmlLabels.XML_TASK_DATA + "'" );
  }

  /***************************************** processTask *****************************************/
  private void processTask() throws IOException, XMLStreamException
  {
    // read the current task's id attribute, which must resolve to one of the pre-allocated slots
    Integer id = null;
    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
      if ( m_xml.getAttributeLocalName( i ).equals( XmlLabels.XML_ID ) )
        id = Integer.parseInt( m_xml.getAttributeValue( i ) );

    // id must resolve to one of the slots pre-allocated by read
    if ( id == null || id < 0 || id >= m_indents.length )
      throw new IOException( "Invalid task id: " + id );
    if ( m_seen[id] )
      throw new IOException( "Duplicate task id: " + id );
    m_seen[id] = true;

    // indentation cannot use the optional-attribute fallback because a default could change the hierarchy
    String indent = m_xml.getAttributeValue( null, XmlLabels.XML_INDENT );
    if ( indent != null )
      try
      {
        m_indents[id] = Integer.parseInt( indent );
      }
      catch ( NumberFormatException exception )
      {
        throw new IOException( "Task " + id + " has invalid indentation: '" + indent + "'", exception );
      }

    for ( int i = 0; i < m_xml.getAttributeCount(); i++ )
    {
      String attrib = m_xml.getAttributeLocalName( i );
      String value = m_xml.getAttributeValue( i );
      try
      {
        // each branch returns null on success, or a description of why the value was rejected
        String problem = switch ( attrib )
        {
          case XmlLabels.XML_ID, XmlLabels.XML_INDENT -> null;
          case XmlLabels.XML_TITLE -> m_tasks.setValue( id, Task.FIELD.Title.ordinal(), value, true );
          case XmlLabels.XML_DURATION -> m_tasks.setValue( id, Task.FIELD.Duration.ordinal(), TimeSpan.parse( value ),
              true );
          case XmlLabels.XML_TYPE -> m_tasks.setValue( id, Task.FIELD.Type.ordinal(), TaskType.valueOf( value ), true );
          case XmlLabels.XML_WORK -> m_tasks.setValue( id, Task.FIELD.Work.ordinal(), TimeSpan.parse( value ), true );
          case XmlLabels.XML_PRIORITY -> m_tasks.setValue( id, Task.FIELD.Priority.ordinal(), Integer.parseInt( value ),
              true );
          case XmlLabels.XML_START -> m_tasks.setValue( id, Task.FIELD.Start.ordinal(), DateTime.parse( value ), true );
          case XmlLabels.XML_END -> m_tasks.setValue( id, Task.FIELD.End.ordinal(), DateTime.parse( value ), true );
          case XmlLabels.XML_DEADLINE -> m_tasks.setValue( id, Task.FIELD.Deadline.ordinal(), DateTime.parse( value ),
              true );
          case XmlLabels.XML_ROUNDING -> m_tasks.setValue( id, Task.FIELD.Rounding.ordinal(), TimeSpan.parse( value ),
              true );
          case XmlLabels.XML_COMMENT -> m_tasks.setValue( id, Task.FIELD.Comment.ordinal(), value, true );
          // apply references after all task titles and the outline have been loaded
          case XmlLabels.XML_PREDS -> {
            m_predecessors[id] = value;
            yield null;
          }
          case XmlLabels.XML_RESOURCES -> {
            m_resources[id] = value;
            yield null;
          }
          // not yet supported by the data model - trace so gaps in loaded data are visible
          case XmlLabels.XML_COST -> "TODO loading task attribute '" + attrib + "'";
          default -> "Unhandled attribute '" + attrib + "' = '" + value + "'";
        };
        if ( problem != null )
          Utils.trace( "Task " + id + ": " + problem );
      }
      catch ( Exception exception )
      {
        // a single bad attribute is dropped rather than losing the rest of the task
        Utils.trace( "Task " + id + " attribute '" + attrib + "': " + exception.getMessage() );
      }
    }
    // ignore any unexpected child content before moving to the next task
    XmlTraversal.skipElement( m_xml );
  }

  /************************************* applyTaskReference **************************************/
  private boolean applyTaskReference( int id, Task.FIELD field, String value )
  {
    // resolve a saved reference and report whether recovery discarded it
    if ( value == null )
      return false;

    String problem = m_tasks.setValue( id, field.ordinal(), value, true );
    if ( problem != null )
      Utils.trace( "Task " + id + " " + field + ": " + problem );
    return problem != null;
  }
}
